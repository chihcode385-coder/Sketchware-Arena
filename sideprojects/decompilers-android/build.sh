#!/bin/bash
# Rebuilds app/libs/{vineflower,fernflower}-*-android.jar. Needs curl, java 17+, ecj.jar (ECJ=path) or javac.
set -e
cd "$(dirname "$0")"
W=work; mkdir -p $W
M=https://repo1.maven.org/maven2
JB=https://www.jetbrains.com/intellij-repository/releases/com/jetbrains/intellij/java/java-decompiler-engine
VF=1.12.0; FF=252.28539.97; ASM=9.11.1
for u in $M/org/ow2/asm/asm/$ASM/asm-$ASM.jar $M/org/ow2/asm/asm-commons/$ASM/asm-commons-$ASM.jar \
         $M/org/vineflower/vineflower/$VF/vineflower-$VF.jar $JB/$FF/java-decompiler-engine-$FF.jar; do
  [ -f $W/$(basename $u) ] || curl -sfL -o $W/$(basename $u) $u
done
CP=$W/asm-$ASM.jar:$W/asm-commons-$ASM.jar
compile() { if [ -n "$ECJ" ]; then java -jar "$ECJ" -8 -nowarn -proc:none -cp "$CP" -d "$2" "$1"; else javac --release 8 -cp "$CP" -d "$2" "$1"; fi; }
compile Patch.java $W/tool
for spec in "vineflower:org/jetbrains/java/decompiler" "fernflower:org/jetbrains/fernflower"; do
  n=${spec%%:*}; pkg=${spec#*:}
  mkdir -p $W/$n-src && sed "s|@PKG@|${pkg//\//.}|" AndroidCompat.java.in > $W/$n-src/AndroidCompat.java
  compile $W/$n-src/AndroidCompat.java $W/$n-compat
done
java -cp $W/tool:$CP Patch $W/vineflower-$VF.jar ../../app/libs/vineflower-$VF-android.jar \
  org/jetbrains/java/decompiler/AndroidCompat $W/vineflower-compat/org/jetbrains/java/decompiler/AndroidCompat.class
java -cp $W/tool:$CP Patch $W/java-decompiler-engine-$FF.jar ../../app/libs/fernflower-$FF-android.jar \
  org/jetbrains/fernflower/AndroidCompat $W/fernflower-compat/org/jetbrains/fernflower/AndroidCompat.class \
  org/jetbrains/java/decompiler/ org/jetbrains/fernflower/
