package com.huanghuang.rsintegration.util;

import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class ReflectTest {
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
