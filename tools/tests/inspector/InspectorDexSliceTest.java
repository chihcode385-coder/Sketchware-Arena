package pro.sketchware.inspector;

import com.android.tools.smali.dexlib2.DexFileFactory;
import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.iface.ClassDef;
import pro.sketchware.apk.module.ApkDecompiler;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.*;

/** Args: base APK (no dex), split APK containing tools/tests/inspector/smali, work directory. */
public class InspectorDexSliceTest {
    public static void main(String[] args) throws Exception {
        File work = new File(args[2]);
        List<File> apks = Arrays.asList(new File(args[0]), new File(args[1]));
        File dex = InspectorDexSlice.extract(apks, "demo.TestActivity", work);
        Set<String> names = new HashSet<>();
        for (ClassDef cls : DexFileFactory.loadDexFile(dex, Opcodes.getDefault()).getClasses()) names.add(cls.getType());
        if (!names.equals(new HashSet<>(Arrays.asList("Ldemo/TestActivity;", "Ldemo/TestActivity$1;"))))
            throw new AssertionError("Unrelated code included or inner lost: " + names);
        String code = ApkDecompiler.inspectClass(Collections.singletonList(dex), "demo.TestActivity", work);
        if (!code.contains("class TestActivity") || !code.contains("findViewById")) throw new AssertionError(code);
        try {
            InspectorDexSlice.extract(apks, "demo.Missing", work);
            throw new AssertionError("Missing class accepted");
        } catch (IOException expected) { }
        File big = new File(work, "oversized.apk");
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(big))) {
            zip.putNextEntry(new ZipEntry("classes.dex"));
            byte[] zeros = new byte[8192];
            for (int i = 0; i < 4096; i++) zip.write(zeros);
            zip.write(0);
            zip.closeEntry();
        }
        try {
            InspectorDexSlice.extract(Collections.singletonList(big), "demo.TestActivity", work);
            throw new AssertionError("Oversized DEX accepted");
        } catch (IOException expected) {
            if (!expected.getMessage().contains("32 MB")) throw expected;
        }
        System.out.println("PASS: split Activity + inner only; sliced JADX; missing class; oversized DEX rejected");
    }
}
