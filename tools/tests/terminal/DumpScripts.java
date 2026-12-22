package pro.sketchware.gradle;
import java.nio.file.*;
import java.lang.reflect.Field;
public final class DumpScripts {
 public static void main(String[] args) throws Exception {
  Path root=Path.of(args[0]);Files.createDirectories(root);
  Files.writeString(root.resolve("cache.sh"), TerminalCache.SHELL);
  for(String cls:new String[]{"pro.sketchware.gradle.TerminalBuild","pro.sketchware.flutter.FlutterBuild","pro.sketchware.flutter.FlutterHotReload"}) {
   Class<?> type=Class.forName(cls);
   for(Field f:type.getDeclaredFields())if(f.getType()==String.class && java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
    f.setAccessible(true);String s=(String)f.get(null);
    if(s!=null && s.contains("\n") && !f.getName().equals("READY_MARKER"))Files.writeString(root.resolve(type.getSimpleName()+"-"+f.getName()+".sh"),s);
   }
  }
 }
}
