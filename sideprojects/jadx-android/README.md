# jadx for Android

`app/libs/jadx-core-1.5.6-android.jar` and `app/libs/jadx-zip-1.5.6-android.jar` are jadx 1.5.6
(io.github.skylot, Apache 2.0) with the calls to Java 9-11 APIs that Android only has from API 33
(and core library desugaring doesn't cover) redirected to `jadx.android.AndroidCompat` /
`CompatPrintWriter` (added to the jadx-zip jar):

- `InputStream.readAllBytes()` / `readNBytes(int)`
- `ByteArrayOutputStream.toString(Charset)`
- `Inflater.setInput(ByteBuffer)`
- `new PrintWriter(File, Charset)` / `new PrintWriter(OutputStream, boolean, Charset)`

Used by APK → Module (Design drawer). Rebuild after a jadx update:

```sh
ASM=asm-9.x.jar:asm-tree-9.x.jar
javac --release 8 -d compat src/jadx/android/*.java
javac -cp $ASM PatchJadx.java
java -cp .:$ASM PatchJadx jadx-core-1.5.6.jar ../../app/libs/jadx-core-1.5.6-android.jar
java -cp .:$ASM PatchJadx jadx-zip-1.5.6.jar ../../app/libs/jadx-zip-1.5.6-android.jar compat
```
