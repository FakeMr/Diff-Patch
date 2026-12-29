package net.transino.diffpatch.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * class 编译噪音比对：javac 给 lambda 起的合成方法名（{@code lambda$foo$0} / {@code lambda$foo$12}）
 * 序号变了不代表代码改了，必须按「未变化」处理。
 */
class ClassFileNoiseComparatorTest {

    private static final String CLASS_NAME = "com/demo/Session";
    private static final Handle BSM = new Handle(Opcodes.H_INVOKESTATIC,
            "java/lang/invoke/LambdaMetafactory", "metafactory",
            "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;"
                    + "Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)"
                    + "Ljava/lang/invoke/CallSite;", false);

    @TempDir
    Path tempDir;

    @Test
    void shouldIgnoreLambdaMethodNameOrdinal(@TempDir Path ignored) throws Exception {
        Path oldClass = write("old/Session.class", classBytes("lambda$foo$12", "first"));
        Path newClass = write("new/Session.class", classBytes("lambda$foo$0", "first"));

        assertThat(Files.readAllBytes(oldClass)).isNotEqualTo(Files.readAllBytes(newClass));
        assertThat(ClassFileNoiseComparator.sameIgnoringCompileNoise(oldClass, newClass)).isTrue();
    }

    @Test
    void shouldStillReportRealChangeInsideLambda(@TempDir Path ignored) throws Exception {
        Path oldClass = write("old2/Session.class", classBytes("lambda$foo$12", "first"));
        Path newClass = write("new2/Session.class", classBytes("lambda$foo$0", "second"));

        assertThat(ClassFileNoiseComparator.sameIgnoringCompileNoise(oldClass, newClass)).isFalse();
    }

    @Test
    void shouldIgnoreMemberOrderAndOrdinalChanges(@TempDir Path ignored) throws Exception {
        // 两个 lambda 的合成方法在 class 里换了先后顺序 + 序号整体平移
        Path oldClass = write("order-old/Session.class",
                classBytesWithTwoLambdas("lambda$foo$15", "lambda$bar$16", false));
        Path newClass = write("order-new/Session.class",
                classBytesWithTwoLambdas("lambda$foo$0", "lambda$bar$1", true));

        assertThat(Files.readAllBytes(oldClass)).isNotEqualTo(Files.readAllBytes(newClass));
        assertThat(ClassFileNoiseComparator.sameIgnoringCompileNoise(oldClass, newClass)).isTrue();
    }

    @Test
    void shouldIgnoreLocalVariableTypeTable(@TempDir Path ignored) throws Exception {
        // 一侧带局部变量泛型签名（LocalVariableTypeTable），另一侧没有：只是调试信息
        Path oldClass = write("lvt-old/Session.class", classBytesWithLocalSignature(null));
        Path newClass = write("lvt-new/Session.class",
                classBytesWithLocalSignature("Ljava/util/Set<Ljava/lang/String;>;"));

        assertThat(Files.readAllBytes(oldClass)).isNotEqualTo(Files.readAllBytes(newClass));
        assertThat(ClassFileNoiseComparator.sameIgnoringCompileNoise(oldClass, newClass)).isTrue();
    }

    @Test
    void shouldIgnoreLocalsInsideSyntheticMethods(@TempDir Path ignored) throws Exception {
        // 合成方法（lambda 体）的局部变量表：一边有、一边没有
        Path oldClass = write("syn-old/Session.class", classBytesSyntheticWithLocal(false));
        Path newClass = write("syn-new/Session.class", classBytesSyntheticWithLocal(true));

        assertThat(Files.readAllBytes(oldClass)).isNotEqualTo(Files.readAllBytes(newClass));
        assertThat(ClassFileNoiseComparator.sameIgnoringCompileNoise(oldClass, newClass)).isTrue();
    }

    @Test
    void shouldIgnoreLabelsOnlyUsedByLocalVariableTable(@TempDir Path ignored) throws Exception {
        // 局部变量表的起止标签不同（一个区间切在中间），字节码指令完全一致
        Path oldClass = write("lbl-old/Session.class", classBytesWithLocalRange(true));
        Path newClass = write("lbl-new/Session.class", classBytesWithLocalRange(false));

        assertThat(Files.readAllBytes(oldClass)).isNotEqualTo(Files.readAllBytes(newClass));
        assertThat(ClassFileNoiseComparator.sameIgnoringCompileNoise(oldClass, newClass)).isTrue();
    }

    @Test
    void shouldStillDetectControlFlowChange(@TempDir Path ignored) throws Exception {
        // 跳转（goto）是实质差异，不能被抹掉
        Path oldClass = write("flow-old/Session.class", classBytesWithGoto(false));
        Path newClass = write("flow-new/Session.class", classBytesWithGoto(true));

        assertThat(ClassFileNoiseComparator.sameIgnoringCompileNoise(oldClass, newClass)).isFalse();
    }

    @Test
    void shouldNormalizeOuterMethodNameOfAnonymousClass(@TempDir Path ignored) throws Exception {
        // 匿名内部类记录「定义在哪个方法里」，那里的 lambda 序号也要归一化
        Path oldClass = write("anon-old/Api$1.class", classBytesAnonymous("lambda$select$3"));
        Path newClass = write("anon-new/Api$1.class", classBytesAnonymous("lambda$select$0"));

        assertThat(ClassFileNoiseComparator.sameIgnoringCompileNoise(oldClass, newClass)).isTrue();
    }

    @Test
    void shouldNormalizeSyntheticNames() {
        assertThat(ClassFileNoiseComparator.syntheticName("lambda$foo$12")).isEqualTo("lambda$foo$*");
        assertThat(ClassFileNoiseComparator.syntheticName("lambda$new$0")).isEqualTo("lambda$new$*");
        assertThat(ClassFileNoiseComparator.syntheticName("lambda$selectSessionOrgList$0"))
                .isEqualTo("lambda$selectSessionOrgList$*");
        assertThat(ClassFileNoiseComparator.syntheticName("access$000")).isEqualTo("access$*");
        assertThat(ClassFileNoiseComparator.syntheticName("selectSessionOrgList"))
                .isEqualTo("selectSessionOrgList");
        assertThat(ClassFileNoiseComparator.syntheticName("")).isEmpty();
    }

    /**
     * 造一个带 lambda 的类：{@code static Runnable foo()} 返回一个 lambda，lambda 体是 {@code lambda$foo$N()}。
     *
     * @param lambdaName 合成方法名（模拟不同编译环境给出的序号）
     * @param text       lambda 体里用的字符串常量，用来构造真实差异
     */
    private byte[] classBytes(String lambdaName, String text) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, CLASS_NAME, null,
                "java/lang/Object", null);

        MethodVisitor foo = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "foo",
                "()Ljava/lang/Runnable;", null, null);
        foo.visitCode();
        Handle impl = new Handle(Opcodes.H_INVOKESTATIC, CLASS_NAME, lambdaName, "()V", false);
        foo.visitInvokeDynamicInsn("run", "()Ljava/lang/Runnable;", BSM,
                Type.getType("()V"), impl, Type.getType("()V"));
        foo.visitInsn(Opcodes.ARETURN);
        foo.visitMaxs(1, 0);
        foo.visitEnd();

        MethodVisitor lambda = writer.visitMethod(
                Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, lambdaName, "()V", null, null);
        lambda.visitCode();
        lambda.visitLdcInsn(text);
        lambda.visitInsn(Opcodes.POP);
        lambda.visitInsn(Opcodes.RETURN);
        lambda.visitMaxs(1, 0);
        lambda.visitEnd();

        writer.visitEnd();
        return writer.toByteArray();
    }

    /**
     * 造一个带两个 lambda 的类：两个合成方法体不同（分别 ldc "one" / "two"），
     * 用 {@code reversed} 控制它们在 class 里的先后顺序。
     */
    private byte[] classBytesWithTwoLambdas(String firstName, String secondName, boolean reversed) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, CLASS_NAME, null,
                "java/lang/Object", null);

        Handle first = new Handle(Opcodes.H_INVOKESTATIC, CLASS_NAME, firstName, "(Ljava/lang/String;)V", false);
        Handle second = new Handle(Opcodes.H_INVOKESTATIC, CLASS_NAME, secondName, "(Ljava/lang/String;)V", false);

        MethodVisitor call = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "call", "()V", null, null);
        call.visitCode();
        call.visitInvokeDynamicInsn("accept", "(Ljava/lang/String;)Ljava/util/function/Consumer;", BSM,
                Type.getType("(Ljava/lang/String;)V"), first, Type.getType("(Ljava/lang/String;)V"));
        call.visitInsn(Opcodes.POP);
        call.visitInvokeDynamicInsn("accept", "(Ljava/lang/String;)Ljava/util/function/Consumer;", BSM,
                Type.getType("(Ljava/lang/String;)V"), second, Type.getType("(Ljava/lang/String;)V"));
        call.visitInsn(Opcodes.POP);
        call.visitInsn(Opcodes.RETURN);
        call.visitMaxs(1, 0);
        call.visitEnd();

        String[] order = reversed
                ? new String[]{secondName, firstName} : new String[]{firstName, secondName};
        for (String name : order) {
            MethodVisitor lambda = writer.visitMethod(
                    Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC,
                    name, "(Ljava/lang/String;)V", null, null);
            lambda.visitCode();
            lambda.visitLdcInsn(name.contains("foo") ? "one" : "two");
            lambda.visitInsn(Opcodes.POP);
            lambda.visitInsn(Opcodes.RETURN);
            lambda.visitMaxs(1, 1);
            lambda.visitEnd();
        }

        writer.visitEnd();
        return writer.toByteArray();
    }

    /** 造一个方法，其局部变量表可选带泛型签名（模拟 LocalVariableTypeTable 的有无） */
    private byte[] classBytesWithLocalSignature(String localSignature) {
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, CLASS_NAME, null,
                "java/lang/Object", null);

        MethodVisitor method = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "collect",
                "(Ljava/lang/String;)V", null, null);
        method.visitCode();
        Label start = new Label();
        Label end = new Label();
        method.visitLabel(start);
        method.visitInsn(Opcodes.RETURN);
        method.visitLabel(end);
        method.visitLocalVariable("rptDate", "Ljava/lang/String;", null, start, end, 0);
        if (localSignature != null) {
            method.visitLocalVariable("stringSet", "Ljava/util/Set;", localSignature, start, end, 1);
        } else {
            method.visitLocalVariable("stringSet", "Ljava/util/Set;", null, start, end, 1);
        }
        method.visitMaxs(0, 0);
        method.visitEnd();

        writer.visitEnd();
        return writer.toByteArray();
    }

    /** 造一个只有合成方法的类，局部变量表可选有无 */
    private byte[] classBytesSyntheticWithLocal(boolean withLocal) {
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, CLASS_NAME, null,
                "java/lang/Object", null);
        MethodVisitor method = writer.visitMethod(
                Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC,
                "lambda$total$19", "(Ljava/util/List;)V", null, null);
        method.visitCode();
        Label start = new Label();
        Label end = new Label();
        method.visitLabel(start);
        method.visitInsn(Opcodes.RETURN);
        method.visitLabel(end);
        if (withLocal) {
            method.visitLocalVariable("finalInfRecTypes", "Ljava/util/List;", null, start, end, 0);
        }
        method.visitMaxs(0, 0);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    /** 局部变量表区间不同：一个 [start,end]，一个 [start,mid] */
    private byte[] classBytesWithLocalRange(boolean splitInMiddle) {
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, CLASS_NAME, null,
                "java/lang/Object", null);
        MethodVisitor method = writer.visitMethod(Opcodes.ACC_STATIC, "work", "()V", null, null);
        method.visitCode();
        Label start = new Label();
        Label middle = new Label();
        Label end = new Label();
        method.visitLabel(start);
        method.visitInsn(Opcodes.RETURN);
        method.visitLabel(middle);
        method.visitInsn(Opcodes.RETURN);
        method.visitLabel(end);
        method.visitLocalVariable(splitInMiddle ? "temp" : "temp", "I", null, start,
                splitInMiddle ? middle : end, 0);
        method.visitMaxs(0, 0);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    /** 有没有 goto：控制流实质差异 */
    private byte[] classBytesWithGoto(boolean withGoto) {
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, CLASS_NAME, null,
                "java/lang/Object", null);
        MethodVisitor method = writer.visitMethod(Opcodes.ACC_STATIC, "work", "()V", null, null);
        method.visitCode();
        method.visitInsn(Opcodes.RETURN);
        if (withGoto) {
            Label target = new Label();
            method.visitJumpInsn(Opcodes.GOTO, target);
            method.visitLabel(target);
            method.visitInsn(Opcodes.RETURN);
        }
        method.visitMaxs(0, 0);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    /** 匿名内部类：外层方法名带 lambda 序号 */
    private byte[] classBytesAnonymous(String outerMethod) {
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_SUPER, CLASS_NAME, null, "java/lang/Object", null);
        writer.visitOuterClass("sample/Api", outerMethod,
                "(Ljava/util/Map;)Lnet/transino/cirs/model/SystemCodeType;");
        writer.visitEnd();
        return writer.toByteArray();
    }

    @Test
    void shouldFoldStringConcatOnlyWhenSwitchIsOn(@TempDir Path ignored) throws Exception {
        // 一边按 append("日") + append("无数据") 拼，一边直接 append("日无数据")
        Path oldClass = write("cat-old/Session.class", classBytesWithConcat(false));
        Path newClass = write("cat-new/Session.class", classBytesWithConcat(true));

        // 开关关闭：指令不同，算修改
        assertThat(ClassFileNoiseComparator.sameIgnoringCompileNoise(oldClass, newClass, false)).isFalse();
        // 开关打开：拼出来的文案一样，算编译噪音
        assertThat(ClassFileNoiseComparator.sameIgnoringCompileNoise(oldClass, newClass, true)).isTrue();
    }

    @Test
    void shouldNotFoldDifferentText(@TempDir Path ignored) throws Exception {
        // 文案真的变了（日无数据 / 日有数据），折叠也不能放过
        Path oldClass = write("txt-old/Session.class", classBytesWithFixedConcat("日无数据"));
        Path newClass = write("txt-new/Session.class", classBytesWithFixedConcat("日有数据"));

        assertThat(ClassFileNoiseComparator.sameIgnoringCompileNoise(oldClass, newClass, true)).isFalse();
    }

    private byte[] classBytesWithConcat(boolean merged) {
        return classBytesWithConcat(merged ? "日无数据" : null);
    }

    /** merged 为 null 时输出 append("日") + append("无数据")，否则输出一次 append(merged) */
    private byte[] classBytesWithConcat(String merged) {
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, CLASS_NAME, null,
                "java/lang/Object", null);
        MethodVisitor method = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
                "message", "()Ljava/lang/String;", null, null);
        method.visitCode();
        method.visitTypeInsn(Opcodes.NEW, "java/lang/StringBuilder");
        method.visitInsn(Opcodes.DUP);
        method.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/StringBuilder", "<init>", "()V", false);
        if (merged == null) {
            method.visitLdcInsn("日");
            method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "append",
                    "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false);
            method.visitLdcInsn("无数据");
            method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "append",
                    "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false);
        } else {
            method.visitLdcInsn(merged);
            method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "append",
                    "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false);
        }
        method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "toString",
                "()Ljava/lang/String;", false);
        method.visitInsn(Opcodes.ARETURN);
        method.visitMaxs(0, 0);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private byte[] classBytesWithFixedConcat(String text) {
        return classBytesWithConcat(text);
    }

    private Path write(String relative, byte[] bytes) throws Exception {        Path file = tempDir.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.write(file, bytes);
        return file;
    }
}
