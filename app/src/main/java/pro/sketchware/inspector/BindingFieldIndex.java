package pro.sketchware.inspector;

import com.android.tools.smali.dexlib2.DexFileFactory;
import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.iface.Method;
import com.android.tools.smali.dexlib2.iface.instruction.*;
import com.android.tools.smali.dexlib2.iface.reference.*;

import java.io.File;
import java.io.IOException;
import java.util.*;

/** Bounded, best-effort register provenance for generated ViewBinding constructors/bind methods.
 * Does not infer fields just by converting an id name to camelCase; tracks numeric ids to constructor fields.
 * No interprocedural/CFG solver: optimized, reflective or custom binding code can remain unresolved. */
public final class BindingFieldIndex {
    public static String comments(File slice) throws IOException {
        StringBuilder out = new StringBuilder();
        for (ClassDef cls : DexFileFactory.loadDexFile(slice, Opcodes.getDefault()).getClasses()) {
            if (!cls.getType().endsWith("Binding;")) continue;
            Map<String, Map<Integer, String>> constructors = new HashMap<>();
            for (Method method : cls.getMethods()) {
                if (!method.getName().equals("<init>") || method.getImplementation() == null) continue;
                int words = 0;
                for (CharSequence type : method.getParameterTypes()) words += wide(type.toString()) ? 2 : 1;
                int receiver = method.getImplementation().getRegisterCount() - words - 1;
                Map<Integer, String> fields = new HashMap<>();
                for (Instruction instruction : method.getImplementation().getInstructions()) {
                    if (!instruction.getOpcode().name().startsWith("IPUT") || !(instruction instanceof TwoRegisterInstruction)
                            || !(instruction instanceof ReferenceInstruction)) continue;
                    TwoRegisterInstruction regs = (TwoRegisterInstruction) instruction;
                    Reference ref = ((ReferenceInstruction) instruction).getReference();
                    if (!(ref instanceof FieldReference) || regs.getRegisterB() != receiver) continue;
                    FieldReference field = (FieldReference) ref;
                    int slot = regs.getRegisterA() - receiver - 1;
                    if (slot >= 0 && slot < words && field.getDefiningClass().equals(cls.getType())) fields.put(slot, field.getName());
                }
                constructors.put(methodKey(method), fields);
            }
            Map<Integer, Set<String>> mapped = new TreeMap<>();
            for (Method method : cls.getMethods()) {
                if (method.getImplementation() == null || method.getName().equals("<init>")) continue;
                Map<Integer, Integer> constants = new HashMap<>();
                Map<Integer, Integer> views = new HashMap<>();
                Integer pending = null;
                for (Instruction instruction : method.getImplementation().getInstructions()) {
                    String op = instruction.getOpcode().name();
                    if (op.startsWith("INVOKE") && instruction instanceof ReferenceInstruction) {
                        Reference reference = ((ReferenceInstruction) instruction).getReference();
                        if (reference instanceof MethodReference) {
                            MethodReference call = (MethodReference) reference;
                            int[] args = registers(instruction);
                            if ((call.getName().equals("findViewById") || call.getName().equals("findChildViewById")) && args.length > 0) {
                                pending = constants.get(args[args.length - 1]);
                                continue;
                            }
                            Map<Integer, String> fields = constructors.get(methodKey(call));
                            if (fields != null && call.getDefiningClass().equals(cls.getType())) {
                                for (Map.Entry<Integer, String> field : fields.entrySet()) {
                                    int argument = field.getKey() + 1;
                                    if (argument >= args.length) continue;
                                    Integer id = views.get(args[argument]);
                                    if (id != null && id != 0) mapped.computeIfAbsent(id, k -> new TreeSet<>()).add(field.getValue());
                                }
                            }
                        }
                    }
                    if (op.startsWith("MOVE_RESULT") && instruction instanceof OneRegisterInstruction) {
                        int reg = ((OneRegisterInstruction) instruction).getRegisterA();
                        constants.remove(reg); views.remove(reg);
                        if (pending != null) views.put(reg, pending);
                        pending = null;
                        continue;
                    }
                    pending = null;
                    if (op.startsWith("MOVE") && instruction instanceof TwoRegisterInstruction) {
                        TwoRegisterInstruction move = (TwoRegisterInstruction) instruction;
                        Integer constant = constants.get(move.getRegisterB());
                        Integer view = views.get(move.getRegisterB());
                        constants.remove(move.getRegisterA()); views.remove(move.getRegisterA());
                        if (constant != null) constants.put(move.getRegisterA(), constant);
                        if (view != null) views.put(move.getRegisterA(), view);
                        continue;
                    }
                    if (op.equals("CHECK_CAST")) continue;
                    if (instruction.getOpcode().setsRegister() && instruction instanceof OneRegisterInstruction) {
                        int reg = ((OneRegisterInstruction) instruction).getRegisterA();
                        constants.remove(reg); views.remove(reg);
                        if (op.startsWith("CONST") && instruction instanceof NarrowLiteralInstruction)
                            constants.put(reg, ((NarrowLiteralInstruction) instruction).getNarrowLiteral());
                    }
                }
            }
            for (Map.Entry<Integer, Set<String>> entry : mapped.entrySet()) for (String field : entry.getValue()) {
                out.append("// Inspector ViewBinding: ").append(entry.getKey()).append(' ')
                        .append(cls.getType().substring(1, cls.getType().length() - 1).replace('/', '.'))
                        .append('.').append(field).append('\n');
                if (out.length() > 65536) throw new IOException("ViewBinding index too large");
            }
        }
        return out.toString();
    }

    private static boolean wide(String type) { return type.equals("J") || type.equals("D"); }
    private static String methodKey(MethodReference method) {
        return method.getDefiningClass() + method.getName() + method.getParameterTypes().toString();
    }
    private static int[] registers(Instruction instruction) {
        if (instruction instanceof FiveRegisterInstruction) {
            FiveRegisterInstruction i = (FiveRegisterInstruction) instruction;
            int[] all = {i.getRegisterC(), i.getRegisterD(), i.getRegisterE(), i.getRegisterF(), i.getRegisterG()};
            return Arrays.copyOf(all, i.getRegisterCount());
        }
        if (instruction instanceof RegisterRangeInstruction) {
            RegisterRangeInstruction i = (RegisterRangeInstruction) instruction;
            int[] all = new int[i.getRegisterCount()];
            for (int n = 0; n < all.length; n++) all[n] = i.getStartRegister() + n;
            return all;
        }
        return new int[0];
    }
}
