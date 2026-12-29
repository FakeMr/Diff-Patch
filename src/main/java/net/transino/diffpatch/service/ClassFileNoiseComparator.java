package net.transino.diffpatch.service;

import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.Attribute;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.TypePath;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * .class 文件的「编译噪音」比对器。
 *
 * <p>同一份源码重新编译，class 文件常常字节不同但运行行为完全一致，典型来源：</p>
 * <ul>
 *   <li>调试信息：LineNumberTable（只决定异常堆栈里报的行号）、SourceFile / SourceDebugExtension；</li>
 *   <li>LocalVariableTable 里 Start / Length 的偏移；</li>
 *   <li>RuntimeInvisibleAnnotations（CLASS 保留，如 Lombok 的 {@code @Generated}）：运行时不可见；</li>
 *   <li>常量池条目的顺序与编号；</li>
 *   <li>StackMapTable（由字节码推导，字节码一致就不会有实质差异）；</li>
 *   <li>javac 自己起的合成方法名里的序号（{@code lambda$foo$0} / {@code lambda$foo$12}、{@code access$000}）：
 *       名字不是源码写的，序号只跟同一类里 lambda / 访问桥的个数与生成顺序有关，换个编译环境就会变；
 *       方法声明、同类调用、{@code invokedynamic} 引导参数、匿名类的 {@code OuterClass} 记录里都会出现这个名字；</li>
 *   <li>字段 / 方法在 class 文件里的先后顺序（由源码里的书写顺序和编译环境决定，不影响运行）；</li>
 *   <li>只被局部变量表范围引用的标签（没有跳转 / 异常表指向它），以及合成方法内部的局部变量表。</li>
 * </ul>
 *
 * <p>会真正影响运行的内容一律参与比对，有一处不同就判定为「确实修改」：</p>
 * <ul>
 *   <li>类版本、访问标志、类名 / 父类 / 接口；</li>
 *   <li>字段与方法的名字、签名、访问标志、常量值；</li>
 *   <li>全部字节码指令（含 ldc 的字符串 / 数字常量、方法引用、lambda 引导方法）；</li>
 *   <li>RuntimeVisible 注解及其参数（Spring 的 {@code @Autowired} 这类，反射可见）；</li>
 *   <li>MethodParameters（编译 {@code -parameters} 后的参数名，Spring / MyBatis 会读）；</li>
 *   <li>LocalVariableTable 的 Name / Slot / 描述符（泛型签名 LocalVariableTypeTable 只给调试器看，不参与比对）。</li>
 * </ul>
 */
public final class ClassFileNoiseComparator {

    private ClassFileNoiseComparator() {
    }

    /**
     * 两个 .class 是否只有编译噪音差异（运行行为等价）。
     * 解析失败（例如加了壳、非标准 class）一律返回 false，交由逐字节比对兜底。
     */
    public static boolean sameIgnoringCompileNoise(Path left, Path right) {
        return sameIgnoringCompileNoise(left, right, false);
    }

    /**
     * 同上，额外可选「折叠字符串拼接写法」：{@code append("A") + append("B")} 与 {@code append("AB")} 视为等价。
     * 这类差异是 javac 折叠相邻字符串常量的方式不同，拼出来的文案完全一样，运行时看不出区别。
     */
    public static boolean sameIgnoringCompileNoise(Path left, Path right, boolean foldStringConcat) {
        try {
            byte[] leftBytes = Files.readAllBytes(left);
            byte[] rightBytes = Files.readAllBytes(right);
            return canonicalize(leftBytes, foldStringConcat).equals(canonicalize(rightBytes, foldStringConcat));
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static String canonicalize(byte[] classBytes, boolean foldStringConcat) {
        ClassReader reader = new ClassReader(classBytes);
        CanonicalClassVisitor visitor = new CanonicalClassVisitor(foldStringConcat);
        reader.accept(visitor, ClassReader.SKIP_FRAMES);
        return visitor.render();
    }

    private static String safe(Object value) {
        return value == null ? "-" : String.valueOf(value);
    }

    /** javac 给 lambda 生成的合成方法名：lambda$<外层方法>$<序号>，序号随编译环境变 */
    private static final Pattern LAMBDA_METHOD = Pattern.compile("^(lambda\\$.+\\$)\\d+$");

    /** javac 给私有成员生成的访问桥：access$000，序号随成员顺序变 */
    private static final Pattern ACCESSOR_METHOD = Pattern.compile("^access\\$\\d+$");

    /** 规范化文本里 ldc 行的前缀 */
    private static final String LDC_PREFIX = "  ldc|";

    /** StringBuilder.append(String) 在规范化文本里的样子（拼接折叠要用） */
    private static final String SB_APPEND_STRING =
            "  call|182|java/lang/StringBuilder|append|(Ljava/lang/String;)Ljava/lang/StringBuilder;|false\n";

    /**
     * 把 javac 自己起的合成方法名里的序号抹掉：{@code lambda$foo$12} 和 {@code lambda$foo$0} 视为同一个方法。
     */
    static String syntheticName(String name) {
        if (name == null || name.isEmpty()) {
            return name;
        }
        Matcher lambda = LAMBDA_METHOD.matcher(name);
        if (lambda.matches()) {
            return lambda.group(1) + "*";
        }
        if (ACCESSOR_METHOD.matcher(name).matches()) {
            return "access$*";
        }
        return name;
    }

    private static String join(String[] values) {
        if (values == null || values.length == 0) {
            return "-";
        }
        StringBuilder builder = new StringBuilder();
        for (String value : values) {
            if (builder.length() > 0) {
                builder.append(',');
            }
            builder.append(value);
        }
        return builder.toString();
    }

    /** 方法引用（lambda 的引导参数等）：名字同样走合成名归一化 */
    private static String handle(Handle handle) {
        if (handle == null) {
            return "-";
        }
        return handle.getTag() + "|" + safe(handle.getOwner()) + "|" + safe(syntheticName(handle.getName()))
                + "|" + safe(handle.getDesc()) + "|" + handle.isInterface();
    }

    /** 只保留 RUNTIME 可见注解；CLASS 保留（如 @Generated）直接忽略 */
    private static AnnotationVisitor annotationVisitor(StringBuilder builder, String prefix,
                                                      String descriptor, boolean visible) {
        if (!visible) {
            return null;
        }
        builder.append(prefix).append(descriptor).append('\n');
        return new CanonicalAnnotationVisitor(builder, prefix + "  ");
    }

    /** 注解内容规范化，注解参数变了就算修改 */
    private static final class CanonicalAnnotationVisitor extends AnnotationVisitor {

        private final StringBuilder builder;

        private final String prefix;

        CanonicalAnnotationVisitor(StringBuilder builder, String prefix) {
            super(Opcodes.ASM9);
            this.builder = builder;
            this.prefix = prefix;
        }

        @Override
        public void visit(String name, Object value) {
            builder.append(prefix).append("value|").append(safe(name)).append('=')
                    .append(value instanceof org.objectweb.asm.Type
                            ? ((org.objectweb.asm.Type) value).getDescriptor() : safe(value))
                    .append('\n');
        }

        @Override
        public void visitEnum(String name, String descriptor, String value) {
            builder.append(prefix).append("enum|").append(safe(name)).append('=')
                    .append(descriptor).append('#').append(value).append('\n');
        }

        @Override
        public AnnotationVisitor visitAnnotation(String name, String descriptor) {
            builder.append(prefix).append("annotation|").append(safe(name)).append('=').append(descriptor).append('\n');
            return new CanonicalAnnotationVisitor(builder, prefix + "  ");
        }

        @Override
        public AnnotationVisitor visitArray(String name) {
            builder.append(prefix).append("array|").append(safe(name)).append('\n');
            return new CanonicalAnnotationVisitor(builder, prefix + "  ");
        }
    }

    private static final class CanonicalClassVisitor extends ClassVisitor {

        /** 类级信息（版本 / 类名 / 父类 / 接口 / 类注解 / 内部类表），顺序无关，直接拼 */
        private final StringBuilder header = new StringBuilder(1024);

        /** 字段与方法各成一块，最后按块排序后再拼：成员在 class 里的先后顺序不算差异 */
        private final List<String> blocks = new ArrayList<String>();

        /** 是否折叠字符串拼接写法差异（append("A")+append("B") ↔ append("AB")） */
        private final boolean foldStringConcat;

        CanonicalClassVisitor(boolean foldStringConcat) {
            super(Opcodes.ASM9);
            this.foldStringConcat = foldStringConcat;
        }

        String render() {
            List<String> sorted = new ArrayList<String>(blocks);
            Collections.sort(sorted);
            StringBuilder builder = new StringBuilder(header.length() + 256);
            builder.append(header);
            for (String block : sorted) {
                builder.append(block);
            }
            return builder.toString();
        }

        @Override
        public void visit(int version, int access, String name, String signature,
                          String superName, String[] interfaces) {
            header.append("class|").append(version).append('|').append(access).append('|')
                    .append(safe(name)).append('|').append(safe(signature)).append('|')
                    .append(safe(superName)).append('|').append(join(interfaces)).append('\n');
        }

        @Override
        public void visitSource(String source, String debug) {
            // SourceFile / SourceDebugExtension 属于调试信息，忽略
        }

        @Override
        public void visitOuterClass(String owner, String name, String descriptor) {
            // 匿名类会记着「我是哪个方法里定义的」；方法是合成 lambda 时，名字里的序号同样要抹掉
            header.append("outer|").append(safe(owner)).append('|').append(safe(syntheticName(name))).append('|')
                    .append(safe(descriptor)).append('\n');
        }

        @Override
        public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            return annotationVisitor(header, "annotation|", descriptor, visible);
        }

        @Override
        public AnnotationVisitor visitTypeAnnotation(int typeRef, TypePath typePath,
                                                    String descriptor, boolean visible) {
            return annotationVisitor(header, "type-annotation|", descriptor, visible);
        }

        @Override
        public void visitAttribute(Attribute attribute) {
            // 非标准属性（厂商自定义）不参与比对
        }

        @Override
        public void visitInnerClass(String name, String outerName, String innerName, int access) {
            header.append("inner|").append(safe(name)).append('|').append(safe(outerName)).append('|')
                    .append(safe(innerName)).append('|').append(access).append('\n');
        }

        @Override
        public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
            final StringBuilder block = new StringBuilder(128);
            block.append("field|").append(access).append('|').append(safe(name)).append('|')
                    .append(safe(descriptor)).append('|').append(safe(signature)).append('|')
                    .append(safe(value)).append('\n');
            return new FieldVisitor(Opcodes.ASM9) {
                @Override
                public AnnotationVisitor visitAnnotation(String annotationDescriptor, boolean visible) {
                    return annotationVisitor(block, "  field-annotation|", annotationDescriptor, visible);
                }

                @Override
                public void visitEnd() {
                    blocks.add(block.toString());
                }
            };
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor,
                                         String signature, String[] exceptions) {
            final StringBuilder block = new StringBuilder(512);
            block.append("method|").append(access).append('|').append(safe(syntheticName(name))).append('|')
                    .append(safe(descriptor)).append('|').append(safe(signature)).append('|')
                    .append(join(exceptions)).append('\n');
            final boolean synthetic = (access & Opcodes.ACC_SYNTHETIC) != 0;
            return new CanonicalMethodVisitor(block, synthetic, foldStringConcat) {
                @Override
                public void visitEnd() {
                    block.append(render());
                    blocks.add(block.toString());
                }
            };
        }
    }

    private static class CanonicalMethodVisitor extends MethodVisitor {

        /** 方法头与反射可见注解（在字节码之前出现），直接拼在这块里 */
        private final StringBuilder builder;

        /** 字节码部分按片段收集：普通字符串原样输出，Label 只在被跳转 / try-catch 引用时才输出 */
        private final List<Object> parts = new ArrayList<Object>();

        /** 合成方法（lambda 体、访问桥）：它们的局部变量表只是调试信息，运行时没人读 */
        private final boolean synthetic;

        /** 是否折叠字符串拼接写法差异 */
        private final boolean foldStringConcat;

        private final Map<Label, Integer> labels = new IdentityHashMap<Label, Integer>();

        CanonicalMethodVisitor(StringBuilder builder, boolean synthetic, boolean foldStringConcat) {
            super(Opcodes.ASM9);
            this.builder = builder;
            this.synthetic = synthetic;
            this.foldStringConcat = foldStringConcat;
        }

        private void add(String line) {
            parts.add(line);
        }

        /** 标签编号只在「被引用」时分配：引用顺序在等价代码里一致，编号也就一致 */
        private int labelId(Label label) {
            Integer id = labels.get(label);
            if (id == null) {
                id = labels.size();
                labels.put(label, id);
            }
            return id;
        }

        /** 收尾：把片段拼成文本；没被任何跳转 / 异常表引用的标签直接丢掉（只为局部变量表范围服务） */
        String render() {
            List<String> lines = new ArrayList<String>(parts.size());
            for (Object part : parts) {
                if (part instanceof Label) {
                    Integer id = labels.get(part);
                    if (id != null) {
                        lines.add("  label|" + id + "\n");
                    }
                } else {
                    lines.add((String) part);
                }
            }
            if (foldStringConcat) {
                lines = foldRepeatedAppends(lines);
            }
            StringBuilder out = new StringBuilder(1024);
            for (String line : lines) {
                out.append(line);
            }
            return out.toString();
        }

        /**
         * 折叠相邻的字符串拼接：{@code ldc "日"; append(String); ldc "无数据"; append(String)}
         * 等价于 {@code ldc "日无数据"; append(String)} —— 拼出来的文案一样，只是 javac 折叠常量的方式不同。
         * 只认紧挨着的 ldc + StringBuilder.append(String)，中间夹了标签 / 别的指令就不动。
         */
        private static List<String> foldRepeatedAppends(List<String> lines) {
            List<String> result = new ArrayList<String>(lines);
            boolean changed = true;
            while (changed) {
                changed = false;
                for (int i = 0; i + 3 < result.size(); i++) {
                    String first = result.get(i);
                    String second = result.get(i + 2);
                    if (!isStringConstant(first) || !SB_APPEND_STRING.equals(result.get(i + 1))) {
                        continue;
                    }
                    if (!isStringConstant(second) || !SB_APPEND_STRING.equals(result.get(i + 3))) {
                        continue;
                    }
                    String merged = "  ldc|" + first.substring(LDC_PREFIX.length(), first.length() - 1)
                            + second.substring(LDC_PREFIX.length(), second.length() - 1) + "\n";
                    result.subList(i, i + 4).clear();
                    result.add(i, merged);
                    result.add(i + 1, SB_APPEND_STRING);
                    changed = true;
                    break;
                }
            }
            return result;
        }

        /** 文本里的 ldc 行：不能确定类型，但只要后面紧跟 append(String) 就一定是字符串常量 */
        private static boolean isStringConstant(String line) {
            return line.startsWith(LDC_PREFIX) && line.endsWith("\n")
                    // 常量里带换行的少见，出现就不折叠，避免按行处理时串行
                    && line.indexOf('\n') == line.length() - 1;
        }

        @Override
        public void visitParameter(String name, int access) {
            add("  param|" + safe(name) + "|" + access + "\n");
        }

        @Override
        public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            return annotationVisitor(builder, "  method-annotation|", descriptor, visible);
        }

        @Override
        public AnnotationVisitor visitAnnotationDefault() {
            return new CanonicalAnnotationVisitor(builder, "  annotation-default|");
        }

        @Override
        public void visitCode() {
            add("  code|\n");
        }

        @Override
        public void visitInsn(int opcode) {
            add("  insn|" + opcode + "\n");
        }

        @Override
        public void visitIntInsn(int opcode, int operand) {
            add("  int|" + opcode + "|" + operand + "\n");
        }

        @Override
        public void visitVarInsn(int opcode, int var) {
            add("  var|" + opcode + "|" + var + "\n");
        }

        @Override
        public void visitTypeInsn(int opcode, String type) {
            add("  type|" + opcode + "|" + safe(type) + "\n");
        }

        @Override
        public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
            add("  field|" + opcode + "|" + safe(owner) + "|" + safe(name) + "|" + safe(descriptor) + "\n");
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean isInterface) {
            add("  call|" + opcode + "|" + safe(owner) + "|" + safe(syntheticName(name)) + "|"
                    + safe(descriptor) + "|" + isInterface + "\n");
        }

        @Override
        public void visitInvokeDynamicInsn(String name, String descriptor, Handle bootstrapMethodHandle,
                                           Object... bootstrapMethodArguments) {
            StringBuilder line = new StringBuilder("  indy|").append(safe(name)).append('|').append(safe(descriptor))
                    .append('|').append(handle(bootstrapMethodHandle));
            if (bootstrapMethodArguments != null) {
                for (Object argument : bootstrapMethodArguments) {
                    line.append('|').append(argument instanceof Handle ? handle((Handle) argument) : safe(argument));
                }
            }
            line.append('\n');
            add(line.toString());
        }

        @Override
        public void visitJumpInsn(int opcode, Label label) {
            add("  jump|" + opcode + "|" + labelId(label) + "\n");
        }

        @Override
        public void visitLabel(Label label) {
            parts.add(label);
        }

        @Override
        public void visitLdcInsn(Object value) {
            add("  ldc|" + safe(value) + "\n");
        }

        @Override
        public void visitIincInsn(int var, int increment) {
            add("  iinc|" + var + "|" + increment + "\n");
        }

        @Override
        public void visitTableSwitchInsn(int min, int max, Label dflt, Label... switchLabels) {
            StringBuilder line = new StringBuilder("  table-switch|").append(min).append('|').append(max)
                    .append('|').append(labelId(dflt));
            for (Label label : switchLabels) {
                line.append('|').append(labelId(label));
            }
            line.append('\n');
            add(line.toString());
        }

        @Override
        public void visitLookupSwitchInsn(Label dflt, int[] keys, Label[] switchLabels) {
            StringBuilder line = new StringBuilder("  lookup-switch|").append(labelId(dflt));
            for (int i = 0; i < keys.length; i++) {
                line.append('|').append(keys[i]).append(':').append(labelId(switchLabels[i]));
            }
            line.append('\n');
            add(line.toString());
        }

        @Override
        public void visitMultiANewArrayInsn(String descriptor, int numDimensions) {
            add("  multianewarray|" + safe(descriptor) + "|" + numDimensions + "\n");
        }

        @Override
        public void visitTryCatchBlock(Label start, Label end, Label handler, String type) {
            add("  try-catch|" + labelId(start) + "|" + labelId(end) + "|" + labelId(handler) + "|"
                    + safe(type) + "\n");
        }

        /**
         * 局部变量表：只比名字 / 描述符 / 槽位；Start / Length 的偏移和泛型签名（LocalVariableTypeTable）
         * 只给调试器看，忽略。
         * 名字必须比 —— 没有编译 -parameters 时 Spring 会用它推断方法参数名。
         */
        @Override
        public void visitLocalVariable(String name, String descriptor, String signature,
                                       Label start, Label end, int index) {
            if (synthetic) {
                // 合成方法（lambda 体 / 访问桥）的局部变量表不进比对：只有调试器看，谁也不会反射读它
                return;
            }
            add("  local|" + safe(name) + "|" + safe(descriptor) + "|" + index + "\n");
        }

        @Override
        public void visitLineNumber(int line, Label start) {
            // 行号只影响异常堆栈显示，忽略
        }

        @Override
        public void visitMaxs(int maxStack, int maxLocals) {
            // 由字节码推导，忽略
        }
    }
}
