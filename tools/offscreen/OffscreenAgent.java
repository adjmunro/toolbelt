import java.lang.classfile.*;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.constant.*;
import java.lang.instrument.*;
import java.lang.reflect.AccessFlag;
import java.security.ProtectionDomain;
import java.util.*;

/**
 * Runs a macOS Java app whose windows never reach the screen. AWT believes they are open, so layout, painting
 * and focus work, but every call that would show a window, take the focus or move the pointer does nothing.
 */
public final class OffscreenAgent {
    private static final ClassDesc WINDOW = ClassDesc.of("java.awt.Window");
    private static final ClassDesc PEER = ClassDesc.of("sun.lwawt.LWWindowPeer");
    private static final ClassDesc PLATFORM_WINDOW = ClassDesc.of("sun.lwawt.macosx.CPlatformWindow");
    private static final ClassDesc FOCUS_PEER = ClassDesc.of("sun.lwawt.LWKeyboardFocusManagerPeer");

    /** Methods that do nothing, or answer false. */
    private static final Map<String, Set<String>> SILENT = Map.of(
        "sun/lwawt/macosx/CWrapper$NSWindow", Set.of(
            "makeKeyAndOrderFront", "makeKeyWindow", "makeMainWindow", "orderFront", "orderFrontIfOnActiveSpace",
            "orderFrontRegardless", "orderWindow", "orderWindowIfOnActiveSpace", "nativeMakeKeyWindow",
            "nativeMakeKeyAndOrderFront", "addChildWindow", "removeChildWindow", "miniaturize", "deminiaturize",
            "zoom", "makeFirstResponder"),
        "sun/lwawt/macosx/CPlatformWindow", Set.of(
            "nativePushNSWindowToFront", "nativePushNSWindowToBack", "nativeRaiseLevel", "nativeDelayShowing",
            "nativeEnterFullScreenMode", "nativeExitFullScreenMode", "_toggleFullScreenMode",
            "nativeSynthesizeMouseEnteredExitedEvents"),
        "sun/lwawt/macosx/LWCToolkit", Set.of("activateApplicationIgnoringOtherApps", "beep", "setCapsLockState"),
        "sun/lwawt/macosx/CRobot", Set.of("mouseEvent", "mouseWheel", "keyEvent"));

    public static void premain(String args, Instrumentation instrumentation) {
        // No Dock icon, no menu bar, and macOS never makes this the active app.
        System.setProperty("apple.awt.UIElement", "true");
        for (Class<?> loaded : instrumentation.getAllLoadedClasses()) {
            if (SILENT.containsKey(loaded.getName().replace('.', '/'))) {
                System.err.println("OffscreenAgent: too late for " + loaded.getName());
                Runtime.getRuntime().halt(97);
            }
        }
        instrumentation.addTransformer(new ClassFileTransformer() {
            @Override
            public byte[] transform(Module module, ClassLoader loader, String name, Class<?> redefined, ProtectionDomain domain, byte[] bytes) {
                Set<String> silent = SILENT.get(name);
                if (silent == null) return null;
                try {
                    return patch(name, silent, bytes);
                } catch (Throwable t) {
                    // A half-patched toolkit would put windows on the screen, so give up instead.
                    t.printStackTrace();
                    Runtime.getRuntime().halt(98);
                    return null;
                }
            }
        });
    }

    private static byte[] patch(String name, Set<String> silent, byte[] bytes) {
        ClassFile classFile = ClassFile.of();
        ClassModel model = classFile.parse(bytes);
        Set<String> missing = new TreeSet<>(silent);
        byte[] result = classFile.transformClass(model, (builder, element) -> {
            if (!(element instanceof MethodModel method)) {
                builder.with(element);
                return;
            }
            String methodName = method.methodName().stringValue();
            if (silent.contains(methodName)) {
                missing.remove(methodName);
                replace(builder, method, OffscreenAgent::doNothing);
            } else if (name.endsWith("/CPlatformWindow") && methodName.equals("requestWindowFocus")) {
                // macOS would call back to say the window has the focus. Say so ourselves.
                replace(builder, method, (code, type) -> code
                    .aload(0).invokevirtual(PLATFORM_WINDOW, "getPeer", MethodTypeDesc.of(PEER))
                    .iconst_1().invokevirtual(PEER, "emulateActivation", MethodTypeDesc.ofDescriptor("(Z)V"))
                    .iconst_1().ireturn());
            } else if (name.endsWith("/CPlatformWindow") && methodName.equals("isActive")) {
                replace(builder, method, (code, type) -> code
                    .invokestatic(FOCUS_PEER, "getInstance", MethodTypeDesc.of(FOCUS_PEER))
                    .invokevirtual(FOCUS_PEER, "getCurrentFocusedWindow", MethodTypeDesc.of(WINDOW))
                    .aload(0).getfield(PLATFORM_WINDOW, "target", WINDOW)
                    .ifThenElse(Opcode.IF_ACMPEQ, yes -> yes.iconst_1().ireturn(), no -> no.iconst_0().ireturn()));
            } else if (name.endsWith("/CPlatformWindow") && methodName.equals("setVisible")) {
                // A new window normally takes the focus.
                builder.transformMethod(method, MethodTransform.transformingCode((code, instruction) -> {
                    if (instruction instanceof ReturnInstruction) {
                        code.iload(1).ifThen(shown -> shown
                            .aload(0).getfield(PLATFORM_WINDOW, "target", WINDOW)
                            .invokevirtual(WINDOW, "isAutoRequestFocus", MethodTypeDesc.ofDescriptor("()Z"))
                            .ifThen(wanted -> wanted
                                .aload(0).getfield(PLATFORM_WINDOW, "target", WINDOW)
                                .invokevirtual(WINDOW, "isFocusableWindow", MethodTypeDesc.ofDescriptor("()Z"))
                                .ifThen(focusable -> focusable
                                    .aload(0).invokevirtual(PLATFORM_WINDOW, "getPeer", MethodTypeDesc.of(PEER))
                                    .iconst_1().invokevirtual(PEER, "emulateActivation", MethodTypeDesc.ofDescriptor("(Z)V")))));
                    }
                    code.with(instruction);
                }));
            } else if (name.endsWith("/LWCToolkit") && methodName.equals("isApplicationActive")) {
                replace(builder, method, (code, type) -> code.iconst_1().ireturn());
            } else {
                builder.with(method);
            }
        });
        if (!missing.isEmpty()) throw new IllegalStateException(name + " has changed, missing " + missing);
        return result;
    }

    private interface Body {
        void write(CodeBuilder code, MethodTypeDesc type);
    }

    private static void replace(ClassBuilder builder, MethodModel method, Body body) {
        int flags = method.flags().flagsMask() & ~AccessFlag.NATIVE.mask();
        builder.withMethodBody(method.methodName().stringValue(), method.methodTypeSymbol(), flags,
            code -> body.write(code, method.methodTypeSymbol()));
    }

    private static void doNothing(CodeBuilder code, MethodTypeDesc type) {
        String result = type.returnType().descriptorString();
        switch (result) {
            case "V" -> code.return_();
            case "Z", "I" -> code.iconst_0().ireturn();
            default -> throw new IllegalStateException("Unexpected return type " + result);
        }
    }
}
