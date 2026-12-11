package com.huanghuang.rsintegration.util;

import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReflectTest {
    @Test
    void inaccessibleJdkMembersReturnEmptyThroughHandleAndHighLevelApis() {
        String target = "encapsulated";
        assertNull(Reflect.getterHandle(String.class, "value"));
        assertNull(Reflect.setterHandle(String.class, "value"));
        assertTrue(Reflect.getField(target, "value").isEmpty());
        assertTrue(Reflect.getIntField(target, "coder").isEmpty());
        Reflect.setField(target, "value", new byte[0]);
        assertEquals("encapsulated", target);
        assertNull(Reflect.methodHandle(String.class, "coder"));
        assertTrue(Reflect.invokeExact(target, "coder", new Class<?>[0]).isEmpty());
        // 失败缓存仍允许候选名回退到可访问成员。
        assertNotNull(Reflect.methodHandleAny(String.class, new String[]{"coder", "length"}));
        assertEquals(12, Reflect.invoke(target, "length").orElseThrow());
    }

    @Test
    void inheritedStaticFieldsSupportReadingAndWritingThroughAnInstance() {
        var target = new ChildFields();
        try {
            assertEquals("static", Reflect.getField(target, "shared").orElseThrow());
            assertEquals(7, Reflect.getIntField(target, "sharedCount").orElseThrow());
            Reflect.setField(target, "shared", "updated");
            Reflect.setField(target, "sharedCount", 12);
            assertEquals("updated", ParentFields.shared);
            assertEquals(12, ParentFields.sharedCount);
            assertEquals(12, Reflect.getField(target, "sharedCount").orElseThrow());
            Reflect.setField(target, "shared", null);
            assertTrue(Reflect.getField(target, "shared").isEmpty());
        } finally {
            ParentFields.shared = "static";
            ParentFields.sharedCount = 7;
        }
    }

    @Test
    void instanceFieldsRetainInheritedReadWriteAndEmptySemantics() {
        var target = new ChildFields();
        Reflect.setField(target, "name", "instance");
        Reflect.setField(target, "count", 3);
        assertEquals("instance", Reflect.getField(target, "name").orElseThrow());
        assertEquals(3, Reflect.getIntField(target, "count").orElseThrow());
        assertTrue(Reflect.getIntField(target, "name").isEmpty());
        assertTrue(Reflect.getField(target, "missing").isEmpty());
        assertTrue(Reflect.getField(null, "shared").isEmpty());
        assertTrue(Reflect.getIntField(null, "sharedCount").isEmpty());
        Reflect.setField(null, "sharedCount", 99);
        assertEquals(7, ParentFields.sharedCount);
    }

    static class ParentFields {
        private static String shared = "static";
        private static int sharedCount = 7;
        private String name;
        private int count;
    }

    static class ChildFields extends ParentFields {}

    @Test
    void staticMethodsAcceptZeroTwoAndThreeArgumentsWithoutReceiver() {
        assertEquals("static", Reflect.call(Reflect.methodHandle(StaticMethods.class, "label"), null));
        MethodHandle pair = Reflect.methodHandle(StaticMethods.class, "sum", int.class, int.class);
        assertNotNull(pair);
        assertEquals(5, (Integer) Reflect.callWithArgs(pair, null, 2, 3));
        assertEquals(5, (Integer) Reflect.callWithArgs(pair, new StaticMethods(), 2, 3));
        MethodHandle triple = Reflect.methodHandle(StaticMethods.class, "sum", int.class, int.class, int.class);
        assertEquals(9, (Integer) Reflect.callWithArgs(triple, null, 2, 3, 4));
    }

    @Test
    void invocationWithInstanceRetainsStaticMethodSupport() {
        StaticMethods target = new StaticMethods();
        assertEquals("static", Reflect.invoke(target, "label").orElseThrow());
        assertEquals(5, Reflect.invoke(target, "sum", 2, 3).orElseThrow());
        assertEquals(9, Reflect.invoke(target, "sum", 2, 3, 4).orElseThrow());
        MethodHandle instance = Reflect.methodHandle(DefaultMethods.class, "increment", int.class);
        assertEquals(3, (Integer) Reflect.callWithArgs(instance, new DefaultMethods(), 2));
        assertNull(Reflect.callWithArgs(instance, null, 2));
    }

    static class StaticMethods {
        static String label() { return "static"; }
        static int sum(int first, int second) { return first + second; }
        static int sum(int first, int second, int third) { return first + second + third; }
    }

    @Test
    void resolvesDefaultMethodsThroughInheritedInterfaces() {
        DefaultMethods target = new DefaultMethods();
        MethodHandle handle = Reflect.methodHandle(target.getClass(), "label");

        assertNotNull(handle);
        assertEquals("default", Reflect.call(handle, target));
        assertEquals("default", Reflect.invoke(target, "label").orElseThrow());
    }

    @Test
    void resolvesAssignableAndBoxedDefaultMethodArguments() {
        DefaultMethods target = new DefaultMethods();

        assertEquals("hello", Reflect.invoke(target, "echo", (Object) "hello").orElseThrow());
        assertEquals(3, Reflect.invoke(target, "increment", 2).orElseThrow());
    }

    @Test
    void classImplementationTakesPrecedenceOverInterfaceDefault() {
        assertEquals("override", Reflect.invoke(new OverriddenMethods(), "label").orElseThrow());
    }

    interface ParentMethods {
        default String label() { return "default"; }
        default CharSequence echo(CharSequence value) { return value; }
        default int increment(int value) { return value + 1; }
    }

    interface ChildMethods extends ParentMethods {}

    static class DefaultMethods implements ChildMethods {}

    static class OverriddenMethods extends DefaultMethods {
        @Override public String label() { return "override"; }
    }
}
