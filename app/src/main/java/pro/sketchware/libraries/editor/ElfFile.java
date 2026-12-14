package pro.sketchware.libraries.editor;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Sketchware Arena: reads and edits an ELF shared library (.so) in memory. Every editable value is a {@link Field}
 * at a fixed file offset, so edits never move data: numbers keep their size and strings can only be as long as the
 * original one (shorter strings are padded with NUL bytes). 32 / 64-bit, little and big endian.
 */
public final class ElfFile {

    /** Kinds of data shown by the editor (the Spinner). */
    public enum Category {
        HEADER, SECTIONS, SEGMENTS, DYNAMIC, LIBRARIES, DYNSYM, FUNCTIONS, JNI, SYMTAB, STRINGS
    }

    /** How the bytes of a {@link Field} are shown and edited. */
    public enum Type {
        /** unsigned number shown as hex (structure fields) */
        HEX_NUMBER,
        /** signed integer, 1 / 2 / 4 / 8 bytes */
        INT,
        /** IEEE float (4 bytes) or double (8 bytes) */
        FLOAT,
        /** NUL-terminated UTF-8 text, size = maximum length */
        STRING,
        /** raw bytes shown as hex pairs */
        BYTES,
        /** read-only file offset of the item (size 0) */
        OFFSET
    }

    /** Data types offered by the editor's Spinner for variables (OBJECT symbols). */
    public enum ValueType {
        AUTO, INT8, INT16, INT32, INT64, FLOAT, DOUBLE, STRING, HEX
    }

    /** One editable (or read-only) value of the file. */
    public static final class Field {
        public final String label;
        public final long offset;
        /** bytes: 1, 2, 4 or 8 for numbers, the maximum length for strings, the byte count for BYTES */
        public final int size;
        public final Type type;
        public final boolean string;
        public final boolean editable;

        Field(String label, long offset, int size, Type type, boolean editable) {
            this.label = label;
            this.offset = offset;
            this.size = size;
            this.type = type;
            this.string = type == Type.STRING;
            this.editable = editable && type != Type.OFFSET;
        }
    }

    /** An entry of a category: its name (maybe editable) and its values. */
    public static final class Item {
        public final String name;
        /** the name as an editable string, null if the name can't be edited */
        public final Field nameField;
        public final String detail;
        public final List<Field> fields = new ArrayList<>();

        Item(String name, Field nameField, String detail) {
            this.name = name;
            this.nameField = nameField;
            this.detail = detail;
        }
    }

    private static final int MAX_STRINGS = 20000;
    private static final int SHT_SYMTAB = 2;
    private static final int SHT_STRTAB = 3;
    private static final int SHT_DYNAMIC = 6;
    private static final int SHT_DYNSYM = 11;
    private static final int SHT_PROGBITS = 1;
    private static final long SHF_WRITE = 1;
    private static final long SHF_ALLOC = 2;
    private static final long SHF_EXECINSTR = 4;

    private final byte[] data;
    public final boolean is64;
    public final boolean littleEndian;

    private static final class Section {
        int index;
        long headerOffset;
        long nameOffset;
        String name;
        int type;
        long flags;
        long addr;
        long offset;
        long size;
        int link;
        long entsize;
    }

    private final List<Section> sections = new ArrayList<>();

    public ElfFile(byte[] data) {
        if (data.length < 52 || data[0] != 0x7f || data[1] != 'E' || data[2] != 'L' || data[3] != 'F') {
            throw new IllegalArgumentException("Not an ELF file");
        }
        this.data = data;
        is64 = data[4] == 2;
        littleEndian = data[5] != 2;
        if (is64 && data.length < 64) throw new IllegalArgumentException("Truncated ELF header");
        readSections();
    }

    public byte[] bytes() {
        return data;
    }

    // ------------------------------------------------------------------ raw access

    public long readNumber(long offset, int size) {
        if (offset < 0 || offset + size > data.length) return 0;
        long value = 0;
        for (int i = 0; i < size; i++) {
            int b = data[(int) offset + (littleEndian ? i : size - 1 - i)] & 0xff;
            value |= ((long) b) << (8 * i);
        }
        return value;
    }

    private void writeNumber(long offset, int size, long value) {
        for (int i = 0; i < size; i++) {
            data[(int) offset + (littleEndian ? i : size - 1 - i)] = (byte) (value >>> (8 * i));
        }
    }

    /** NUL-terminated string at a file offset ("" outside the file). */
    public String readString(long offset) {
        if (offset < 0 || offset >= data.length) return "";
        int end = (int) offset;
        while (end < data.length && data[end] != 0) end++;
        return new String(data, (int) offset, end - (int) offset, StandardCharsets.UTF_8);
    }

    private int stringLength(long offset) {
        if (offset < 0 || offset >= data.length) return 0;
        int end = (int) offset;
        while (end < data.length && data[end] != 0) end++;
        return end - (int) offset;
    }

    public String format(Field field) {
        switch (field.type) {
            case STRING:
                return readString(field.offset);
            case OFFSET:
                return "0x" + Long.toHexString(field.offset);
            case BYTES:
                return hexBytes(field.offset, Math.min(field.size, 64)) + (field.size > 64 ? " … (" + field.size + " bytes)" : "");
            case FLOAT: {
                long bits = readNumber(field.offset, field.size);
                return field.size == 4 ? String.valueOf(Float.intBitsToFloat((int) bits)) : String.valueOf(Double.longBitsToDouble(bits));
            }
            case INT: {
                long value = signed(readNumber(field.offset, field.size), field.size);
                return value + "  (0x" + Long.toHexString(readNumber(field.offset, field.size)) + ")";
            }
            default: {
                long value = readNumber(field.offset, field.size);
                if (field.size == 8 && value < 0) return "0x" + Long.toHexString(value);
                return "0x" + Long.toHexString(value) + " (" + value + ")";
            }
        }
    }

    /** Same as {@link #format}; kept for callers that show any field. */
    public String formatField(Field field) {
        return format(field);
    }

    private static long signed(long value, int size) {
        if (size >= 8) return value;
        int shift = 64 - 8 * size;
        return (value << shift) >> shift;
    }

    private String hexBytes(long offset, int count) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < count && offset + i < data.length; i++) {
            if (i > 0) sb.append(' ');
            sb.append(String.format(Locale.ROOT, "%02x", data[(int) offset + i] & 0xff));
        }
        return sb.toString();
    }

    /** Current value as the edit dialog shows it. */
    public String editableText(Field field) {
        switch (field.type) {
            case STRING:
                return readString(field.offset);
            case BYTES:
                return hexBytes(field.offset, field.size);
            case FLOAT: {
                long bits = readNumber(field.offset, field.size);
                return field.size == 4 ? String.valueOf(Float.intBitsToFloat((int) bits)) : String.valueOf(Double.longBitsToDouble(bits));
            }
            case INT:
                return String.valueOf(signed(readNumber(field.offset, field.size), field.size));
            default:
                return "0x" + Long.toHexString(readNumber(field.offset, field.size));
        }
    }

    /**
     * Changes a value. Numbers: decimal or 0x hex, they must fit the field size. Strings: UTF-8, at most
     * {@link Field#size} bytes. Bytes: exactly {@link Field#size} hex pairs.
     *
     * @throws IllegalArgumentException with a message for the user when the value can't be written
     */
    public void set(Field field, String text) {
        if (!field.editable) throw new IllegalArgumentException("This value can't be edited");
        switch (field.type) {
            case STRING: {
                byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
                if (bytes.length > field.size) {
                    throw new IllegalArgumentException("Too long: " + bytes.length + " bytes, the maximum is " + field.size
                            + " (the file's layout must not move)");
                }
                if (text.indexOf('\0') >= 0) throw new IllegalArgumentException("NUL characters aren't allowed");
                for (int i = 0; i < field.size; i++) data[(int) field.offset + i] = i < bytes.length ? bytes[i] : 0;
                return;
            }
            case BYTES: {
                String hex = text.replaceAll("(?i)0x", "").replaceAll("[\\s,:-]", "");
                if (hex.length() != field.size * 2 || !hex.matches("[0-9a-fA-F]*")) {
                    throw new IllegalArgumentException("Enter exactly " + field.size + " bytes as hex (e.g. 0a ff 10)");
                }
                for (int i = 0; i < field.size; i++) {
                    data[(int) field.offset + i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
                }
                return;
            }
            case FLOAT: {
                double value;
                try {
                    value = Double.parseDouble(text.trim());
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Not a number: " + text);
                }
                long bits = field.size == 4 ? Float.floatToRawIntBits((float) value) & 0xffffffffL : Double.doubleToRawLongBits(value);
                writeNumber(field.offset, field.size, bits);
                return;
            }
            default: {
                long value = parseNumber(text);
                if (field.size < 8) {
                    long max = (1L << (8 * field.size)) - 1;
                    long min = -(1L << (8 * field.size - 1));
                    if (value > max || value < min) {
                        throw new IllegalArgumentException("Out of range for " + field.size + " bytes");
                    }
                }
                writeNumber(field.offset, field.size, value);
            }
        }
    }

    static long parseNumber(String text) {
        String t = text.trim().replace("_", "");
        boolean negative = t.startsWith("-");
        if (negative) t = t.substring(1);
        try {
            long value;
            if (t.startsWith("0x") || t.startsWith("0X")) {
                value = Long.parseUnsignedLong(t.substring(2), 16);
            } else {
                value = Long.parseUnsignedLong(t);
            }
            return negative ? -value : value;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Not a number: " + text);
        }
    }

    // ------------------------------------------------------------------ structure

    private int addrSize() {
        return is64 ? 8 : 4;
    }

    private long shoff() {
        return readNumber(is64 ? 40 : 32, addrSize());
    }

    private long phoff() {
        return readNumber(is64 ? 32 : 28, addrSize());
    }

    private int shentsize() {
        return (int) readNumber(is64 ? 58 : 46, 2);
    }

    private int shnum() {
        return (int) readNumber(is64 ? 60 : 48, 2);
    }

    private int shstrndx() {
        return (int) readNumber(is64 ? 62 : 50, 2);
    }

    private int phentsize() {
        return (int) readNumber(is64 ? 54 : 42, 2);
    }

    private int phnum() {
        return (int) readNumber(is64 ? 56 : 44, 2);
    }

    private void readSections() {
        sections.clear();
        long shoff = shoff();
        int count = shnum();
        int entsize = shentsize();
        if (shoff <= 0 || count <= 0 || entsize <= 0 || shoff + (long) count * entsize > data.length) return;
        for (int i = 0; i < count; i++) {
            long h = shoff + (long) i * entsize;
            Section s = new Section();
            s.index = i;
            s.headerOffset = h;
            s.nameOffset = readNumber(h, 4);
            s.type = (int) readNumber(h + 4, 4);
            if (is64) {
                s.flags = readNumber(h + 8, 8);
                s.addr = readNumber(h + 16, 8);
                s.offset = readNumber(h + 24, 8);
                s.size = readNumber(h + 32, 8);
                s.link = (int) readNumber(h + 40, 4);
                s.entsize = readNumber(h + 56, 8);
            } else {
                s.flags = readNumber(h + 8, 4);
                s.addr = readNumber(h + 12, 4);
                s.offset = readNumber(h + 16, 4);
                s.size = readNumber(h + 20, 4);
                s.link = (int) readNumber(h + 24, 4);
                s.entsize = readNumber(h + 36, 4);
            }
            sections.add(s);
        }
        int strndx = shstrndx();
        Section shstr = strndx < sections.size() ? sections.get(strndx) : null;
        for (Section s : sections) {
            s.name = shstr == null ? "#" + s.index : readString(shstr.offset + s.nameOffset);
        }
    }

    private Section sectionOfType(int type) {
        for (Section s : sections) if (s.type == type) return s;
        return null;
    }

    private Section section(int index) {
        return index >= 0 && index < sections.size() ? sections.get(index) : null;
    }

    /** Virtual address → file offset (PT_LOAD segments), -1 if unmapped. */
    private long vaddrToOffset(long vaddr) {
        long ph = phoff();
        int count = phnum();
        int size = phentsize();
        for (int i = 0; i < count; i++) {
            long h = ph + (long) i * size;
            if (h + size > data.length) break;
            if (readNumber(h, 4) != 1) continue; // PT_LOAD
            long offset = readNumber(h + (is64 ? 8 : 4), addrSize());
            long va = readNumber(h + (is64 ? 16 : 8), addrSize());
            long filesz = readNumber(h + (is64 ? 32 : 16), addrSize());
            if (vaddr >= va && vaddr < va + filesz) return offset + (vaddr - va);
        }
        return -1;
    }

    // ------------------------------------------------------------------ items

    public List<Item> items(Category category) {
        return switch (category) {
            case HEADER -> header();
            case SECTIONS -> sectionItems();
            case SEGMENTS -> segments();
            case DYNAMIC -> dynamic(false);
            case LIBRARIES -> dynamic(true);
            case DYNSYM -> symbols(sectionOfType(SHT_DYNSYM), 0);
            case FUNCTIONS -> symbols(sectionOfType(SHT_DYNSYM), 1);
            case JNI -> symbols(sectionOfType(SHT_DYNSYM), 2);
            case SYMTAB -> symbols(sectionOfType(SHT_SYMTAB), 0);
            case STRINGS -> strings();
        };
    }

    private Item single(String name, Field field) {
        Item item = new Item(name, null, null);
        item.fields.add(field);
        return item;
    }

    private List<Item> header() {
        List<Item> out = new ArrayList<>();
        int a = addrSize();
        out.add(single("Class", new Field("EI_CLASS (1 = 32-bit, 2 = 64-bit)", 4, 1, Type.HEX_NUMBER, false)));
        out.add(single("Data", new Field("EI_DATA (1 = little endian, 2 = big endian)", 5, 1, Type.HEX_NUMBER, false)));
        out.add(single("OS ABI", new Field("EI_OSABI", 7, 1, Type.HEX_NUMBER, true)));
        out.add(single("Type", new Field("e_type (3 = shared object)", 16, 2, Type.HEX_NUMBER, true)));
        out.add(single("Machine", new Field("e_machine (" + machineName() + ")", 18, 2, Type.HEX_NUMBER, true)));
        out.add(single("Version", new Field("e_version", 20, 4, Type.HEX_NUMBER, true)));
        out.add(single("Entry point", new Field("e_entry", 24, a, Type.HEX_NUMBER, true)));
        out.add(single("Program headers offset", new Field("e_phoff", is64 ? 32 : 28, a, Type.HEX_NUMBER, true)));
        out.add(single("Section headers offset", new Field("e_shoff", is64 ? 40 : 32, a, Type.HEX_NUMBER, true)));
        out.add(single("Flags", new Field("e_flags", is64 ? 48 : 36, 4, Type.HEX_NUMBER, true)));
        out.add(single("Header size", new Field("e_ehsize", is64 ? 52 : 40, 2, Type.HEX_NUMBER, true)));
        out.add(single("Program header size", new Field("e_phentsize", is64 ? 54 : 42, 2, Type.HEX_NUMBER, true)));
        out.add(single("Program headers", new Field("e_phnum", is64 ? 56 : 44, 2, Type.HEX_NUMBER, true)));
        out.add(single("Section header size", new Field("e_shentsize", is64 ? 58 : 46, 2, Type.HEX_NUMBER, true)));
        out.add(single("Sections", new Field("e_shnum", is64 ? 60 : 48, 2, Type.HEX_NUMBER, true)));
        out.add(single("Section names index", new Field("e_shstrndx", is64 ? 62 : 50, 2, Type.HEX_NUMBER, true)));
        return out;
    }

    public String machineName() {
        int m = (int) readNumber(18, 2);
        return switch (m) {
            case 3 -> "x86";
            case 40 -> "ARM";
            case 62 -> "x86_64";
            case 183 -> "AArch64";
            case 243 -> "RISC-V";
            case 8 -> "MIPS";
            default -> "machine " + m;
        };
    }

    public String summary() {
        return machineName() + " · " + (is64 ? "64-bit" : "32-bit") + " · " + (littleEndian ? "little endian" : "big endian")
                + " · " + sections.size() + " sections";
    }

    private List<Item> sectionItems() {
        List<Item> out = new ArrayList<>();
        Section shstr = section(shstrndx());
        for (Section s : sections) {
            Field nameField = shstr == null || s.index == 0 ? null
                    : new Field("sh_name", shstr.offset + s.nameOffset, stringLength(shstr.offset + s.nameOffset), Type.STRING, true);
            Item item = new Item(s.name.isEmpty() ? "#" + s.index : s.name, nameField, sectionTypeName(s.type));
            long h = s.headerOffset;
            int a = addrSize();
            item.fields.add(new Field("sh_type", h + 4, 4, Type.HEX_NUMBER, true));
            item.fields.add(new Field("sh_flags", h + 8, a, Type.HEX_NUMBER, true));
            item.fields.add(new Field("sh_addr", h + (is64 ? 16 : 12), a, Type.HEX_NUMBER, true));
            item.fields.add(new Field("sh_offset", h + (is64 ? 24 : 16), a, Type.HEX_NUMBER, true));
            item.fields.add(new Field("sh_size", h + (is64 ? 32 : 20), a, Type.HEX_NUMBER, true));
            item.fields.add(new Field("sh_link", h + (is64 ? 40 : 24), 4, Type.HEX_NUMBER, true));
            item.fields.add(new Field("sh_info", h + (is64 ? 44 : 28), 4, Type.HEX_NUMBER, true));
            item.fields.add(new Field("sh_addralign", h + (is64 ? 48 : 32), a, Type.HEX_NUMBER, true));
            item.fields.add(new Field("sh_entsize", h + (is64 ? 56 : 36), a, Type.HEX_NUMBER, true));
            out.add(item);
        }
        return out;
    }

    private static String sectionTypeName(int type) {
        return switch (type) {
            case 0 -> "NULL";
            case 1 -> "PROGBITS";
            case 2 -> "SYMTAB";
            case 3 -> "STRTAB";
            case 4 -> "RELA";
            case 5 -> "HASH";
            case 6 -> "DYNAMIC";
            case 7 -> "NOTE";
            case 8 -> "NOBITS";
            case 9 -> "REL";
            case 11 -> "DYNSYM";
            case 14 -> "INIT_ARRAY";
            case 15 -> "FINI_ARRAY";
            case 0x6ffffff6 -> "GNU_HASH";
            case 0x6ffffffe -> "VERNEED";
            case 0x6fffffff -> "VERSYM";
            case 0x70000001 -> "ARM_EXIDX";
            case 0x70000003 -> "ARM_ATTRIBUTES";
            default -> "0x" + Integer.toHexString(type);
        };
    }

    private List<Item> segments() {
        List<Item> out = new ArrayList<>();
        long ph = phoff();
        int count = phnum();
        int size = phentsize();
        int a = addrSize();
        for (int i = 0; i < count; i++) {
            long h = ph + (long) i * size;
            if (h + size > data.length) break;
            int type = (int) readNumber(h, 4);
            Item item = new Item(segmentTypeName(type), null, "#" + i);
            item.fields.add(new Field("p_type", h, 4, Type.HEX_NUMBER, true));
            item.fields.add(new Field("p_flags (1 = X, 2 = W, 4 = R)", h + (is64 ? 4 : 24), 4, Type.HEX_NUMBER, true));
            item.fields.add(new Field("p_offset", h + (is64 ? 8 : 4), a, Type.HEX_NUMBER, true));
            item.fields.add(new Field("p_vaddr", h + (is64 ? 16 : 8), a, Type.HEX_NUMBER, true));
            item.fields.add(new Field("p_paddr", h + (is64 ? 24 : 12), a, Type.HEX_NUMBER, true));
            item.fields.add(new Field("p_filesz", h + (is64 ? 32 : 16), a, Type.HEX_NUMBER, true));
            item.fields.add(new Field("p_memsz", h + (is64 ? 40 : 20), a, Type.HEX_NUMBER, true));
            item.fields.add(new Field("p_align", h + (is64 ? 48 : 28), a, Type.HEX_NUMBER, true));
            out.add(item);
        }
        return out;
    }

    private static String segmentTypeName(int type) {
        return switch (type) {
            case 0 -> "NULL";
            case 1 -> "LOAD";
            case 2 -> "DYNAMIC";
            case 3 -> "INTERP";
            case 4 -> "NOTE";
            case 6 -> "PHDR";
            case 7 -> "TLS";
            case 0x6474e550 -> "GNU_EH_FRAME";
            case 0x6474e551 -> "GNU_STACK";
            case 0x6474e552 -> "GNU_RELRO";
            case 0x6474e553 -> "GNU_PROPERTY";
            case 0x70000001 -> "ARM_EXIDX";
            default -> "0x" + Integer.toHexString(type);
        };
    }

    private static String dynamicTagName(long tag) {
        return switch ((int) tag) {
            case 0 -> "NULL";
            case 1 -> "NEEDED";
            case 2 -> "PLTRELSZ";
            case 3 -> "PLTGOT";
            case 4 -> "HASH";
            case 5 -> "STRTAB";
            case 6 -> "SYMTAB";
            case 7 -> "RELA";
            case 8 -> "RELASZ";
            case 9 -> "RELAENT";
            case 10 -> "STRSZ";
            case 11 -> "SYMENT";
            case 12 -> "INIT";
            case 13 -> "FINI";
            case 14 -> "SONAME";
            case 15 -> "RPATH";
            case 16 -> "SYMBOLIC";
            case 17 -> "REL";
            case 18 -> "RELSZ";
            case 19 -> "RELENT";
            case 20 -> "PLTREL";
            case 21 -> "DEBUG";
            case 22 -> "TEXTREL";
            case 23 -> "JMPREL";
            case 24 -> "BIND_NOW";
            case 25 -> "INIT_ARRAY";
            case 26 -> "FINI_ARRAY";
            case 27 -> "INIT_ARRAYSZ";
            case 28 -> "FINI_ARRAYSZ";
            case 29 -> "RUNPATH";
            case 30 -> "FLAGS";
            case 0x6ffffef5 -> "GNU_HASH";
            case 0x6ffffffb -> "FLAGS_1";
            case 0x6ffffff0 -> "VERSYM";
            case 0x6ffffffe -> "VERNEED";
            case 0x6fffffff -> "VERNEEDNUM";
            default -> "0x" + Long.toHexString(tag);
        };
    }

    /** File offset of the dynamic string table. */
    private long dynstrOffset(Section dynamicSection) {
        if (dynamicSection != null) {
            Section strtab = section(dynamicSection.link);
            if (strtab != null && strtab.type == SHT_STRTAB) return strtab.offset;
        }
        Section dynstr = null;
        for (Section s : sections) if (".dynstr".equals(s.name)) dynstr = s;
        return dynstr == null ? -1 : dynstr.offset;
    }

    private List<Item> dynamic(boolean librariesOnly) {
        List<Item> out = new ArrayList<>();
        Section dyn = sectionOfType(SHT_DYNAMIC);
        long start;
        long size;
        if (dyn != null) {
            start = dyn.offset;
            size = dyn.size;
        } else {
            start = -1;
            size = 0;
            long ph = phoff();
            for (int i = 0; i < phnum(); i++) {
                long h = ph + (long) i * phentsize();
                if (h + phentsize() > data.length) break;
                if (readNumber(h, 4) == 2) {
                    start = readNumber(h + (is64 ? 8 : 4), addrSize());
                    size = readNumber(h + (is64 ? 32 : 16), addrSize());
                }
            }
            if (start < 0) return out;
        }
        long strtab = dynstrOffset(dyn);
        if (strtab < 0) {
            // stripped section headers: DT_STRTAB is a virtual address
            for (long p = start; p + 2L * addrSize() <= start + size && p + 2L * addrSize() <= data.length; p += 2L * addrSize()) {
                if (readNumber(p, addrSize()) == 5) strtab = vaddrToOffset(readNumber(p + addrSize(), addrSize()));
            }
        }
        int a = addrSize();
        int index = 0;
        for (long p = start; p + 2L * a <= start + size && p + 2L * a <= data.length; p += 2L * a, index++) {
            long tag = readNumber(p, a);
            long value = readNumber(p + a, a);
            boolean stringTag = tag == 1 || tag == 14 || tag == 15 || tag == 29;
            if (librariesOnly && !stringTag) {
                if (tag == 0) break;
                continue;
            }
            if (stringTag && strtab >= 0) {
                long so = strtab + value;
                Field nameField = new Field("string", so, stringLength(so), Type.STRING, true);
                Item item = new Item(readString(so), nameField, dynamicTagName(tag));
                item.fields.add(nameField);
                if (!librariesOnly) item.fields.add(new Field("d_val (string offset)", p + a, a, Type.HEX_NUMBER, true));
                out.add(librariesOnly ? item : renamed(item, dynamicTagName(tag) + ": " + readString(so)));
            } else {
                Item item = new Item(dynamicTagName(tag), null, "#" + index);
                item.fields.add(new Field("d_tag", p, a, Type.HEX_NUMBER, true));
                item.fields.add(new Field("d_val", p + a, a, Type.HEX_NUMBER, true));
                out.add(item);
            }
            if (tag == 0) break;
        }
        return out;
    }

    private static Item renamed(Item item, String name) {
        Item copy = new Item(name, item.nameField, item.detail);
        copy.fields.addAll(item.fields);
        return copy;
    }

    /**
     * @param filter 0 all, 1 defined functions, 2 JNI (Java_*, JNI_OnLoad / JNI_OnUnload)
     */
    private List<Item> symbols(Section table, int filter) {
        List<Item> out = new ArrayList<>();
        if (table == null) return out;
        Section strtab = section(table.link);
        if (strtab == null) return out;
        int entsize = is64 ? 24 : 16;
        long count = table.size / entsize;
        for (long i = 1; i < count; i++) {
            long s = table.offset + i * entsize;
            if (s + entsize > data.length) break;
            long nameOff = readNumber(s, 4);
            int info = (int) readNumber(s + (is64 ? 4 : 12), 1);
            int shndx = (int) readNumber(s + (is64 ? 6 : 14), 2);
            int type = info & 0xf;
            int bind = info >> 4;
            long so = strtab.offset + nameOff;
            String name = readString(so);
            if (filter == 1 && (type != 2 || shndx == 0)) continue;
            if (filter == 2 && !(name.startsWith("Java_") || name.equals("JNI_OnLoad") || name.equals("JNI_OnUnload"))) continue;
            Field nameField = nameOff == 0 ? null : new Field("st_name", so, stringLength(so), Type.STRING, true);
            String detail = symbolTypeName(type) + " · " + symbolBindName(bind) + (shndx == 0 ? " · undefined" : "");
            Item item = new Item(name.isEmpty() ? "#" + i : name, nameField, detail);
            if (nameField != null) item.fields.add(nameField);
            item.fields.add(new Field("st_value", s + (is64 ? 8 : 4), addrSize(), Type.HEX_NUMBER, true));
            item.fields.add(new Field("st_size", s + (is64 ? 16 : 8), addrSize(), Type.HEX_NUMBER, true));
            item.fields.add(new Field("st_info (bind << 4 | type)", s + (is64 ? 4 : 12), 1, Type.HEX_NUMBER, true));
            item.fields.add(new Field("st_other (visibility)", s + (is64 ? 5 : 13), 1, Type.HEX_NUMBER, true));
            item.fields.add(new Field("st_shndx", s + (is64 ? 6 : 14), 2, Type.HEX_NUMBER, true));
            out.add(item);
        }
        return out;
    }

    private static String symbolTypeName(int type) {
        return switch (type) {
            case 0 -> "NOTYPE";
            case 1 -> "OBJECT";
            case 2 -> "FUNC";
            case 3 -> "SECTION";
            case 4 -> "FILE";
            case 6 -> "TLS";
            case 10 -> "IFUNC";
            default -> "type " + type;
        };
    }

    private static String symbolBindName(int bind) {
        return switch (bind) {
            case 0 -> "LOCAL";
            case 1 -> "GLOBAL";
            case 2 -> "WEAK";
            case 10 -> "UNIQUE";
            default -> "bind " + bind;
        };
    }

    // ------------------------------------------------------------------ variables

    /**
     * Global variables (defined OBJECT symbols stored in the file, i.e. not .bss) with their value shown as
     * {@code type}. Arrays get one field per element (up to 256).
     */
    public List<Item> variables(ValueType type) {
        List<Item> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Section table : sections) {
            if (table.type != SHT_DYNSYM && table.type != SHT_SYMTAB) continue;
            Section strtab = section(table.link);
            if (strtab == null) continue;
            int entsize = is64 ? 24 : 16;
            long count = table.size / entsize;
            for (long i = 1; i < count; i++) {
                long s = table.offset + i * entsize;
                if (s + entsize > data.length) break;
                int info = (int) readNumber(s + (is64 ? 4 : 12), 1);
                int shndx = (int) readNumber(s + (is64 ? 6 : 14), 2);
                if ((info & 0xf) != 1 || shndx == 0 || shndx >= 0xff00) continue; // OBJECT, defined
                Section home = section(shndx);
                if (home == null || home.type == 8 /* NOBITS */) continue;
                long value = readNumber(s + (is64 ? 8 : 4), addrSize());
                long size = readNumber(s + (is64 ? 16 : 8), addrSize());
                long offset = home.offset + (value - home.addr);
                if (size <= 0 || offset < 0 || offset + size > data.length || offset < home.offset || offset + size > home.offset + home.size) {
                    continue;
                }
                long nameOff = readNumber(s, 4);
                long so = strtab.offset + nameOff;
                String name = readString(so);
                if (!seen.add(name + "@" + offset)) continue;
                Field nameField = nameOff == 0 ? null : new Field("name", so, stringLength(so), Type.STRING, true);
                String detail = home.name + " · " + size + " bytes · 0x" + Long.toHexString(offset);
                Item item = new Item(name.isEmpty() ? "#" + i : name, nameField, detail);
                addValueFields(item, offset, (int) Math.min(size, Integer.MAX_VALUE), type);
                out.add(item);
            }
        }
        Collections.sort(out, (a, b) -> a.name.compareToIgnoreCase(b.name));
        return out;
    }

    private void addValueFields(Item item, long offset, int size, ValueType type) {
        int element;
        Type fieldType = Type.INT;
        switch (type) {
            case INT8 -> element = 1;
            case INT16 -> element = 2;
            case INT32 -> element = 4;
            case INT64 -> element = 8;
            case FLOAT -> {
                element = 4;
                fieldType = Type.FLOAT;
            }
            case DOUBLE -> {
                element = 8;
                fieldType = Type.FLOAT;
            }
            case STRING -> {
                if (size == addrSize()) {
                    // const char *name = "..." → the string the pointer points at
                    long target = vaddrToOffset(readNumber(offset, size));
                    if (target > 0 && target < data.length && stringLength(target) > 0) {
                        item.fields.add(new Field("*string", target, stringLength(target), Type.STRING, true));
                        item.fields.add(new Field("pointer", offset, size, Type.HEX_NUMBER, true));
                        return;
                    }
                }
                int max = Math.max(0, Math.min(size, data.length - (int) offset) - 1);
                item.fields.add(new Field("string", offset, max, Type.STRING, max > 0));
                return;
            }
            case HEX -> {
                item.fields.add(new Field("bytes", offset, size, Type.BYTES, true));
                return;
            }
            default -> {
                // AUTO
                if (size == 1 || size == 2 || size == 4 || size == 8) {
                    item.fields.add(new Field("value", offset, size, Type.INT, true));
                    if (size == addrSize()) {
                        long target = vaddrToOffset(readNumber(offset, size));
                        if (target > 0 && target < data.length && stringLength(target) >= 2 && isValidUtf8((int) target, stringLength(target))) {
                            item.fields.add(new Field("*string", target, stringLength(target), Type.STRING, true));
                        }
                    }
                } else if (stringLength(offset) > 0 && stringLength(offset) < size && isValidUtf8((int) offset, stringLength(offset))) {
                    item.fields.add(new Field("string", offset, size - 1, Type.STRING, true));
                } else {
                    item.fields.add(new Field("bytes", offset, size, Type.BYTES, true));
                }
                return;
            }
        }
        int count = size / element;
        if (count == 0) {
            item.fields.add(new Field("bytes", offset, size, Type.BYTES, true));
            return;
        }
        int shown = Math.min(count, 256);
        for (int k = 0; k < shown; k++) {
            item.fields.add(new Field(count == 1 ? "value" : "[" + k + "]", offset + (long) k * element, element, fieldType, true));
        }
    }

    /** Text strings (4+ printable characters) of the read-only / data sections. */
    private List<Item> strings() {
        List<Item> out = new ArrayList<>();
        for (Section s : sections) {
            if (s.type != SHT_PROGBITS || (s.flags & SHF_ALLOC) == 0 || (s.flags & SHF_EXECINSTR) != 0) continue;
            if (s.offset <= 0 || s.offset + s.size > data.length) continue;
            boolean rodata = (s.flags & SHF_WRITE) == 0;
            int end = (int) (s.offset + s.size);
            int i = (int) s.offset;
            while (i < end && out.size() < MAX_STRINGS) {
                int start = i;
                while (i < end && isTextByte(data[i])) i++;
                int length = i - start;
                if (i < end && data[i] == 0 && length >= 4 && isValidUtf8(start, length)) {
                    String text = new String(data, start, length, StandardCharsets.UTF_8);
                    Field field = new Field("string", start, length, Type.STRING, true);
                    Item item = new Item(text, field, s.name + " · 0x" + Integer.toHexString(start));
                    item.fields.add(field);
                    item.fields.add(new Field("file offset", start, 0, Type.OFFSET, false));
                    out.add(item);
                }
                i++;
            }
            if (!rodata && out.size() >= MAX_STRINGS) break;
        }
        return out;
    }

    private static boolean isTextByte(byte b) {
        int c = b & 0xff;
        return c == '\t' || c == '\n' || c == '\r' || (c >= 0x20 && c < 0x7f) || c >= 0x80;
    }

    private boolean isValidUtf8(int start, int length) {
        int i = start;
        int end = start + length;
        int printable = 0;
        while (i < end) {
            int c = data[i] & 0xff;
            int extra;
            if (c < 0x80) {
                extra = 0;
                if (c >= 0x20) printable++;
            } else if ((c & 0xe0) == 0xc0) {
                extra = 1;
            } else if ((c & 0xf0) == 0xe0) {
                extra = 2;
            } else if ((c & 0xf8) == 0xf0) {
                extra = 3;
            } else {
                return false;
            }
            for (int k = 1; k <= extra; k++) {
                if (i + k >= end || (data[i + k] & 0xc0) != 0x80) return false;
            }
            if (extra > 0) printable++;
            i += extra + 1;
        }
        return printable * 2 >= length || printable >= 4;
    }

    @Override
    public String toString() {
        return String.format(Locale.ROOT, "ELF %s", summary());
    }
}
