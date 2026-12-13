package pro.sketchware.libraries.resolver;

import java.lang.reflect.Array;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Makes ECJ's annotation processing model behave like javac's where processors depend on it: ECJ's
 * {@code PackageElement.toString()} is "package com.example" (javac: "com.example"), which processors such as Glide's
 * use as the package of the code they generate.
 * <p>
 * Each processor gets a view (proxies) of ECJ's environment and elements; objects passed back to ECJ are unwrapped, so
 * ECJ still sees its own classes. One instance per compilation: the same element always gets the same proxy.
 * Only reflection is used (javax.lang.model isn't part of android.jar).
 */
final class AptCompat {
    private static final String PROCESSOR = "javax.annotation.processing.Processor";
    private final Map<Object, Object> proxies = new IdentityHashMap<>();

    static Object[] wrap(List<Object> processors) {
        AptCompat compat = new AptCompat();
        Object[] out = new Object[processors.size()];
        for (int i = 0; i < out.length; i++) out[i] = compat.processor(processors.get(i));
        return out;
    }

    private static Class<?> findInterface(Class<?> c, String name) {
        for (; c != null; c = c.getSuperclass()) {
            for (Class<?> i : c.getInterfaces()) {
                if (i.getName().equals(name)) return i;
                Class<?> deeper = findInterface(i, name);
                if (deeper != null) return deeper;
            }
        }
        return null;
    }

    private static boolean is(Object o, String interfaceName) {
        return o != null && findInterface(o.getClass(), interfaceName) != null;
    }

    private Object processor(Object p) {
        Class<?> processorInterface = findInterface(p.getClass(), PROCESSOR);
        if (processorInterface == null) return p;
        return Proxy.newProxyInstance(processorInterface.getClassLoader(), new Class<?>[]{processorInterface}, (proxy, method, args) -> {
            String name = method.getName();
            if (name.equals("toString") && args == null) return p.toString();
            if (name.equals("hashCode") && args == null) return p.hashCode();
            if (name.equals("equals") && args != null && args.length == 1) return proxy == args[0];
            if (name.equals("init") || name.equals("process") || name.equals("getCompletions")) {
                if (args != null) for (int i = 0; i < args.length; i++) args[i] = out(args[i]);
            }
            return invoke(method, p, args);
        });
    }

    private static boolean isModelInterface(Class<?> c) {
        String n = c.getName();
        return n.startsWith("javax.lang.model.") || n.equals("javax.annotation.processing.ProcessingEnvironment")
                || n.equals("javax.annotation.processing.RoundEnvironment") || n.equals("javax.annotation.processing.Filer")
                || n.equals("javax.annotation.processing.Messager");
    }

    private static void collectInterfaces(Class<?> c, Set<Class<?>> out) {
        for (; c != null; c = c.getSuperclass()) {
            for (Class<?> i : c.getInterfaces()) {
                if (isModelInterface(i) || i == CharSequence.class || i == Comparable.class) out.add(i);
                collectInterfaces(i, out);
            }
        }
    }

    /** ECJ → processor */
    Object out(Object o) {
        if (o == null || Proxy.isProxyClass(o.getClass()) && Proxy.getInvocationHandler(o) instanceof Handler) return o;
        if (o instanceof List) {
            List<Object> l = new ArrayList<>();
            for (Object x : (List<?>) o) l.add(out(x));
            return l;
        }
        if (o instanceof Set) {
            Set<Object> s = new LinkedHashSet<>();
            for (Object x : (Set<?>) o) s.add(out(x));
            return s;
        }
        if (o instanceof Map) {
            Map<Object, Object> m = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) o).entrySet()) m.put(out(e.getKey()), out(e.getValue()));
            return m;
        }
        Object cached = proxies.get(o);
        if (cached != null) return cached;
        Set<Class<?>> interfaces = new LinkedHashSet<>();
        collectInterfaces(o.getClass(), interfaces);
        boolean model = false;
        for (Class<?> i : interfaces) model |= isModelInterface(i);
        if (!model) return o;
        ClassLoader loader = null;
        for (Class<?> i : interfaces) if (isModelInterface(i)) loader = i.getClassLoader();
        Object proxy = Proxy.newProxyInstance(loader, interfaces.toArray(new Class<?>[0]), new Handler(o));
        proxies.put(o, proxy);
        return proxy;
    }

    /** processor → ECJ */
    Object in(Object o) {
        if (o == null) return null;
        if (Proxy.isProxyClass(o.getClass()) && Proxy.getInvocationHandler(o) instanceof Handler) {
            return ((Handler) Proxy.getInvocationHandler(o)).target;
        }
        Set<Class<?>> visitorInterfaces = new LinkedHashSet<>();
        for (String v : new String[]{"javax.lang.model.element.ElementVisitor", "javax.lang.model.type.TypeVisitor",
                "javax.lang.model.element.AnnotationValueVisitor"}) {
            Class<?> i = findInterface(o.getClass(), v);
            if (i != null) visitorInterfaces.add(i);
        }
        if (!visitorInterfaces.isEmpty()) {
            // ECJ calls visitXxx(itself, p): the processor's visitor must get proxies too
            Object visitor = o;
            return Proxy.newProxyInstance(visitorInterfaces.iterator().next().getClassLoader(),
                    visitorInterfaces.toArray(new Class<?>[0]), (proxy, method, args) -> {
                if (args != null) for (int i = 0; i < args.length; i++) args[i] = out(args[i]);
                return invoke(method, visitor, args);
            });
        }
        if (o.getClass().isArray() && !o.getClass().getComponentType().isPrimitive()) {
            int n = Array.getLength(o);
            Object copy = Array.newInstance(o.getClass().getComponentType(), n);
            for (int i = 0; i < n; i++) Array.set(copy, i, in(Array.get(o, i)));
            return copy;
        }
        if (o instanceof List) {
            List<Object> l = new ArrayList<>();
            for (Object x : (List<?>) o) l.add(in(x));
            return l;
        }
        if (o instanceof Collection) {
            Set<Object> s = new LinkedHashSet<>();
            for (Object x : (Collection<?>) o) s.add(in(x));
            return s;
        }
        return o;
    }

    private static Object invoke(Method method, Object target, Object[] args) throws Throwable {
        try {
            if (!method.isAccessible()) method.setAccessible(true);
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause() != null ? e.getCause() : e;
        }
    }

    private final class Handler implements InvocationHandler {
        final Object target;

        Handler(Object target) {
            this.target = target;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            int count = args == null ? 0 : args.length;
            if (name.equals("equals") && count == 1) return target.equals(in(args[0]));
            if (name.equals("hashCode") && count == 0) return target.hashCode();
            if (name.equals("toString") && count == 0) {
                if (is(target, "javax.lang.model.element.PackageElement")) {
                    // javac's PackageElement.toString() is the qualified name
                    Method qualifiedName = findInterface(target.getClass(), "javax.lang.model.element.PackageElement")
                            .getMethod("getQualifiedName");
                    return String.valueOf(qualifiedName.invoke(target));
                }
                return target.toString();
            }
            if (args != null) for (int i = 0; i < args.length; i++) args[i] = in(args[i]);
            return out(AptCompat.invoke(method, target, args));
        }
    }
}
