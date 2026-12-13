package me.aleksilassila.litematica.printer.testsupport;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/** Headless fixtures need constructor-free game objects and temporary replacements for cached clients.
 * Keep the JDK-internal dependency here, outside the mod and its Java API surface. */
public final class UnsafeTestAccess {
    private static final Object UNSAFE;
    private static final Method ALLOCATE;
    private static final Method FIELD_BASE;
    private static final Method FIELD_OFFSET;
    private static final Method PUT_OBJECT;

    static {
        try {
            var type = Class.forName("sun.misc.Unsafe");
            var field = type.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            UNSAFE = field.get(null);
            ALLOCATE = type.getMethod("allocateInstance", Class.class);
            FIELD_BASE = type.getMethod("staticFieldBase", Field.class);
            FIELD_OFFSET = type.getMethod("staticFieldOffset", Field.class);
            PUT_OBJECT = type.getMethod("putObject", Object.class, long.class, Object.class);
        } catch (ReflectiveOperationException error) {
            throw new ExceptionInInitializerError(error);
        }
    }

    private UnsafeTestAccess() {}

    public static <T> T allocate(Class<T> type) throws ReflectiveOperationException {
        return type.cast(ALLOCATE.invoke(UNSAFE, type));
    }

    public static void setStaticReference(Field field, Object value) {
        if (!Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) {
            throw new IllegalArgumentException("Expected a static reference field " + field);
        }
        try {
            PUT_OBJECT.invoke(UNSAFE, FIELD_BASE.invoke(UNSAFE, field), FIELD_OFFSET.invoke(UNSAFE, field),
                    field.getType().cast(value));
        } catch (ReflectiveOperationException error) {
            throw new AssertionError("Cannot replace fixture field " + field, error);
        }
    }
}
