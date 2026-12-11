package com.huanghuang.rsintegration.util;

import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class ReflectTest {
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
