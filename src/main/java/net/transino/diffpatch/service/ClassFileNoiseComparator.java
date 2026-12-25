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
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * .class 文件的「编译噪音」比对器。
 *
 * <p>同一份源码重新编译，class 文件常常字节不同但运行行为完全一致，典型来源：</p>
 * <ul>
 *   <li>调试信息：LineNumberTable（只决定异常堆栈里报的行号）、SourceFile / SourceDebugExtension；</li>
 *   <li>LocalVariableTable 里 Start / Length 的偏移；</li>
 *   <li>RuntimeInvisibleAnnotations（CLASS 保留，如 Lombok 的 {@code @Generated}）：运行时不可见；</li>
 *   <li>常量池条目的顺序与编号；</li>
 *   <li>StackMapTable（由字节码推导，字节码一致就不会有实质差异）。</li>
 * </ul>
 *
 * <p>会真正影响运行的内容一律参与比对，有一处不同就判定为「确实修改」：</p>
 * <ul>
 *   <li>类版本、访问标志、类名 / 父类 / 接口；</li>
 *   <li>字段与方法的名字、签名、访问标志、常量值；</li>
 *   <li>全部字节码指令（含 ldc 的字符串 / 数字常量、方法引用、lambda 引导方法）；</li>
 *   <li>RuntimeVisible 注解及其参数（Spring 的 {@code @Autowired} 这类，反射可见）；</li>
 *   <li>MethodParameters（编译 {@code -parameters} 后的参数名，Spring / MyBatis 会读）；</li>
 *   <li>LocalVariableTable 的 Name / Signature / Slot（未编译 -parameters 时 Spring 用它推断参数名）。</li>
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
        try {
            byte[] leftBytes = Files.readAllBytes(left);
            byte[] rightBytes = Files.readAllBytes(right);
            return canonicalize(leftBytes).equals(canonicalize(rightBytes));
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static String canonicalize(byte[] classBytes) {
        StringBuilder builder = new StringBuilder(4096);
        ClassReader reader = new ClassReader(classBytes);
        reader.accept(new CanonicalClassVisitor(builder), ClassReader.SKIP_FRAMES);
        return builder.toString();
    }

    private static String safe(Object value) {
        return value == null ? "-" : String.valueOf(value);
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
                    .append(value instanceof org.objectweb.asm.Type ? ((org.objectweb.asm.Type) value).getDescriptor() : safe(value))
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

        private final StringBuilder builder;

        CanonicalClassVisitor(StringBuilder builder) {
            super(Opcodes.ASM9);
            this.builder = builder;
        }

        @Override
        public void visit(int version, int access, String name, String signature,
                          String superName, String[] interfaces) {
            builder.append("class|").append(version).append('|').append(access).append('|')
                    .append(safe(name)).append('|').append(safe(signature)).append('|')
                    .append(safe(superName)).append('|').append(join(interfaces)).append('\n');
        }

        @Override
        public void visitSource(String source, String debug) {
            // SourceFile / SourceDebugExtension 属于调试信息，忽略
        }

        @Override
        public void visitOuterClass(String owner, String name, String descriptor) {
            builder.append("outer|").append(safe(owner)).append('|').append(safe(name)).append('|')
                    .append(safe(descriptor)).append('\n');
        }

        @Override
        public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            return annotationVisitor(builder, "annotation|", descriptor, visible);
        }

        @Override
        public AnnotationVisitor visitTypeAnnotation(int typeRef, TypePath typePath,
                                                    String descriptor, boolean visible) {
            return annotationVisitor(builder, "type-annotation|", descriptor, visible);
        }

        @Override
        public void visitAttribute(Attribute attribute) {
            // 非标准属性（厂商自定义）不参与比对
        }

        @Override
        public void visitInnerClass(String name, String outerName, String innerName, int access) {
            builder.append("inner|").append(safe(name)).append('|').append(safe(outerName)).append('|')
                    .append(safe(innerName)).append('|').append(access).append('\n');
        }

        @Override
        public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
            builder.append("field|").append(access).append('|').append(safe(name)).append('|')
                    .append(safe(descriptor)).append('|').append(safe(signature)).append('|')
                    .append(safe(value)).append('\n');
            return new FieldVisitor(Opcodes.ASM9) {
                @Override
                public AnnotationVisitor visitAnnotation(String annotationDescriptor, boolean visible) {
                    return annotationVisitor(builder, "  field-annotation|", annotationDescriptor, visible);
                }
            };
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor,
                                         String signature, String[] exceptions) {
            builder.append("method|").append(access).append('|').append(safe(name)).append('|')
                    .append(safe(descriptor)).append('|').append(safe(signature)).append('|')
                    .append(join(exceptions)).append('\n');
            return new CanonicalMethodVisitor(builder);
        }
    }

    private static final class CanonicalMethodVisitor extends MethodVisitor {

        private final StringBuilder builder;

        private final Map<Label, Integer> labels = new IdentityHashMap<Label, Integer>();

        CanonicalMethodVisitor(StringBuilder builder) {
            super(Opcodes.ASM9);
            this.builder = builder;
        }

        private int labelId(Label label) {
            Integer id = labels.get(label);
            if (id == null) {
                id = labels.size();
                labels.put(label, id);
            }
            return id;
        }

        @Override
        public void visitParameter(String name, int access) {
            builder.append("  param|").append(safe(name)).append('|').append(access).append('\n');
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
            builder.append("  code|").append('\n');
        }

        @Override
        public void visitInsn(int opcode) {
            builder.append("  insn|").append(opcode).append('\n');
        }

        @Override
        public void visitIntInsn(int opcode, int operand) {
            builder.append("  int|").append(opcode).append('|').append(operand).append('\n');
        }

        @Override
        public void visitVarInsn(int opcode, int var) {
            builder.append("  var|").append(opcode).append('|').append(var).append('\n');
        }

        @Override
        public void visitTypeInsn(int opcode, String type) {
            builder.append("  type|").append(opcode).append('|').append(safe(type)).append('\n');
        }

        @Override
        public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
            builder.append("  field|").append(opcode).append('|').append(safe(owner)).append('|')
                    .append(safe(name)).append('|').append(safe(descriptor)).append('\n');
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean isInterface) {
            builder.append("  call|").append(opcode).append('|').append(safe(owner)).append('|')
                    .append(safe(name)).append('|').append(safe(descriptor)).append('|')
                    .append(isInterface).append('\n');
        }

        @Override
        public void visitInvokeDynamicInsn(String name, String descriptor, Handle bootstrapMethodHandle,
                                           Object... bootstrapMethodArguments) {
            builder.append("  indy|").append(safe(name)).append('|').append(safe(descriptor)).append('|')
                    .append(safe(bootstrapMethodHandle));
            if (bootstrapMethodArguments != null) {
                for (Object argument : bootstrapMethodArguments) {
                    builder.append('|').append(safe(argument));
                }
            }
            builder.append('\n');
        }

        @Override
        public void visitJumpInsn(int opcode, Label label) {
            builder.append("  jump|").append(opcode).append('|').append(labelId(label)).append('\n');
        }

        @Override
        public void visitLabel(Label label) {
            builder.append("  label|").append(labelId(label)).append('\n');
        }

        @Override
        public void visitLdcInsn(Object value) {
            builder.append("  ldc|").append(safe(value)).append('\n');
        }

        @Override
        public void visitIincInsn(int var, int increment) {
            builder.append("  iinc|").append(var).append('|').append(increment).append('\n');
        }

        @Override
        public void visitTableSwitchInsn(int min, int max, Label dflt, Label... labels) {
            builder.append("  table-switch|").append(min).append('|').append(max).append('|')
                    .append(labelId(dflt));
            for (Label label : labels) {
                builder.append('|').append(labelId(label));
            }
            builder.append('\n');
        }

        @Override
        public void visitLookupSwitchInsn(Label dflt, int[] keys, Label[] labels) {
            builder.append("  lookup-switch|").append(labelId(dflt));
            for (int i = 0; i < keys.length; i++) {
                builder.append('|').append(keys[i]).append(':').append(labelId(labels[i]));
            }
            builder.append('\n');
        }

        @Override
        public void visitMultiANewArrayInsn(String descriptor, int numDimensions) {
            builder.append("  multianewarray|").append(safe(descriptor)).append('|').append(numDimensions).append('\n');
        }

        @Override
        public void visitTryCatchBlock(Label start, Label end, Label handler, String type) {
            builder.append("  try-catch|").append(labelId(start)).append('|').append(labelId(end)).append('|')
                    .append(labelId(handler)).append('|').append(safe(type)).append('\n');
        }

        /**
         * 局部变量表：只比名字 / 描述符 / 签名 / 槽位，Start、Length 的偏移属于调试信息忽略。
         * 名字必须比 —— 没有编译 -parameters 时 Spring 会用它推断方法参数名。
         */
        @Override
        public void visitLocalVariable(String name, String descriptor, String signature,
                                       Label start, Label end, int index) {
            builder.append("  local|").append(safe(name)).append('|').append(safe(descriptor)).append('|')
                    .append(safe(signature)).append('|').append(index).append('\n');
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
