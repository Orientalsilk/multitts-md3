package org.nobody.multitts.cloud;


import org.nobody.multitts.cloud.core.HostReflection;
import org.junit.Test;

import java.lang.reflect.Method;

import static org.junit.Assert.*;

/** fix146：宿主反射腿的集中入口 HostReflection 的纯 JVM 回归。 */
public class HostReflectionTest {

    public static class Fixture {
        public static String staticValue = "init";
        public String value = "instance";
        public int number = 7;

        public Fixture() {
        }

        public Fixture(String value) {
            this.value = value;
        }

        public static String greet(String name) {
            return "hi " + name;
        }

        public static String pick(Object o) {
            return "object:" + o;
        }

        public static String pick(String s) {
            return "string:" + s;
        }

        public String concat(String suffix) {
            return value + suffix;
        }

        public int add(int delta) {
            return number + delta;
        }
    }

    @Test
    public void testMissingHostClassIsSilentAndCached() {
        String missing = "no.such.HostClass_" + System.nanoTime();
        assertNull(HostReflection.findClass(missing));
        assertFalse(HostReflection.classExists(missing));
        assertNull(HostReflection.getStaticField(missing, "x"));
        assertNull(HostReflection.callStatic(missing, "run"));
        assertNull(HostReflection.findMethodExact(null, "run"));
    }

    @Test
    public void testStaticFieldReadWriteAndMethodCall() {
        assertEquals("init", HostReflection.getStaticField(Fixture.class, "staticValue"));
        assertTrue(HostReflection.setStaticField(Fixture.class, "staticValue", "changed"));
        assertEquals("changed", Fixture.staticValue);
        assertEquals("changed", HostReflection.getStaticField(Fixture.class, "staticValue"));

        Object r = HostReflection.callStatic(Fixture.class, "greet", "李丽质");
        assertEquals("hi 李丽质", r);
        // 同名重载按实参类型精确匹配
        assertEquals("string:abc", HostReflection.callStatic(Fixture.class, "pick", "abc"));
        assertEquals("object:123", HostReflection.callStatic(Fixture.class, "pick", Integer.valueOf(123)));
        // 不存在的方法/字段安全返回 null，不抛异常
        assertNull(HostReflection.callStatic(Fixture.class, "noSuchMethod", "x"));
        assertNull(HostReflection.getStaticField(Fixture.class, "noSuchField"));
    }

    @Test
    public void testInstanceFieldMethodAndConstructor() {
        Fixture f = (Fixture) HostReflection.newInstance(Fixture.class, new Class<?>[]{String.class}, "你好");
        assertNotNull(f);
        assertEquals("你好", f.value);
        assertEquals("你好！", HostReflection.call(f, "concat", "！"));
        assertEquals("instance：", HostReflection.call(new Fixture(), "concat", "："));
        // int 实参走装箱兼容匹配
        assertEquals(Integer.valueOf(10), HostReflection.call(f, "add", Integer.valueOf(3)));

        assertEquals("你好", HostReflection.getField(f, "value"));
        assertTrue(HostReflection.setField(f, "value", "改"));
        assertEquals("改", f.value);

        assertNull(HostReflection.newInstance(Fixture.class, new Class<?>[]{Integer.class}, 1));
        assertNull(HostReflection.call(null, "concat", "x"));
    }

    @Test
    public void testMethodLookupIsCachedAndExactLookupHandlesClassParam() {
        Method m1 = HostReflection.findMethodExact(Fixture.class, "greet", String.class);
        Method m2 = HostReflection.findMethodExact(Fixture.class, "greet", String.class);
        assertNotNull(m1);
        assertSame(m1, m2);
        assertNull(HostReflection.findMethodExact(Fixture.class, "greet", Integer.class));
    }
}