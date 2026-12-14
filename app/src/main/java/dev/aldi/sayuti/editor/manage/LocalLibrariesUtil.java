package dev.aldi.sayuti.editor.manage;

import static pro.sketchware.utility.FileUtil.deleteFile;
import static pro.sketchware.utility.FileUtil.getExternalStorageDir;
import static pro.sketchware.utility.FileUtil.isExistFile;
import static pro.sketchware.utility.FileUtil.listDirAsFile;
import static pro.sketchware.utility.FileUtil.readFile;
import static pro.sketchware.utility.FileUtil.writeFile;

import com.google.gson.Gson;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;

import mod.hey.studios.util.Helper;
import pro.sketchware.utility.SketchwarePaths;

public class LocalLibrariesUtil {
    private static final String localLibsPath = SketchwarePaths.getRootPath().concat("/libs/local_libs/");

    public static List<LocalLibrary> getAllLocalLibraries() {
        ArrayList<File> localLibraryFiles = new ArrayList<>();
        listDirAsFile(localLibsPath, localLibraryFiles);
        localLibraryFiles.sort(new LocalLibrariesComparator());

        List<LocalLibrary> localLibraries = new LinkedList<>();
        for (File libraryFile : localLibraryFiles) {
            if (libraryFile.isDirectory()) {
                localLibraries.add(LocalLibrary.fromFile(libraryFile));
            }
        }

        return localLibraries;
    }

    public static ArrayList<HashMap<String, Object>> getLocalLibraries(String scId) {
        File localLibFile = getLocalLibFile(scId);
        String fileContent;
        if (!localLibFile.exists() || (fileContent = readFile(localLibFile.getAbsolutePath())).isEmpty()) {
            writeFile(localLibFile.getAbsolutePath(), "[]");
            return new ArrayList<>();
        }
        return new Gson().fromJson(fileContent, Helper.TYPE_MAP_LIST);
    }

    public static void deleteSelectedLocalLibraries(String scId, List<LocalLibrary> localLibraries, ArrayList<HashMap<String, Object>> projectUsedLibs) {
        localLibraries.removeIf(library -> {
            if (library.isSelected()) {
                deleteFile(localLibsPath.concat(library.getName()));
                if (projectUsedLibs != null) {
                    int indexToRemove = -1;
                    for (int i = 0; i < projectUsedLibs.size(); i++) {
                        Map<String, Object> libraryMap = projectUsedLibs.get(i);
                        if (library.getName().equals(libraryMap.get("name").toString())) {
                            indexToRemove = i;
                            break;
                        }
                    }
                    if (indexToRemove != -1) {
                        projectUsedLibs.remove(indexToRemove);
                    }
                }
                return true;
            }
            return false;
        });
        if (projectUsedLibs != null)
            rewriteLocalLibFile(scId, new Gson().toJson(projectUsedLibs));
    }

    public static File getLocalLibFile(String scId) {
        return new File(SketchwarePaths.getRootPath().concat("/data/").concat(scId.concat("/local_library")));
    }

    public static void rewriteLocalLibFile(String scId, String newContent) {
        writeFile(getLocalLibFile(scId).getAbsolutePath(), newContent);
    }

    public static HashMap<String, Object> createLibraryMap(String name, String dependency) {
        String configPath = localLibsPath + name + "/config";
        String resPath = localLibsPath + name + "/res";
        String jarPath = localLibsPath + name + "/classes.jar";
        String dexPath = localLibsPath + name + "/classes.dex";
        String manifestPath = localLibsPath + name + "/AndroidManifest.xml";
        String pgRulesPath = localLibsPath + name + "/proguard.txt";
        String assetsPath = localLibsPath + name + "/assets";

        HashMap<String, Object> localLibrary = new HashMap<>();
        localLibrary.put("name", name);
        if (dependency != null) {
            localLibrary.put("dependency", dependency);
        }
        if (isExistFile(configPath)) {
            localLibrary.put("packageName", readFile(configPath));
        }
        if (isExistFile(resPath)) {
            localLibrary.put("resPath", resPath);
        }
        if (isExistFile(jarPath)) {
            localLibrary.put("jarPath", jarPath);
        }
        if (isExistFile(dexPath)) {
            localLibrary.put("dexPath", dexPath);
        }
        if (isExistFile(manifestPath)) {
            localLibrary.put("manifestPath", manifestPath);
        }
        if (isExistFile(pgRulesPath)) {
            localLibrary.put("pgRulesPath", pgRulesPath);
        }
        if (isExistFile(assetsPath)) {
            localLibrary.put("assetsPath", assetsPath);
        }
        return localLibrary;
    }

    /* Sketchware Arena: single library actions of the long-press sheet */

    public static File getLibraryDir(String name) {
        return new File(localLibsPath + name);
    }

    /** Error message for an invalid new library name, or null. */
    public static String validateLibraryName(String name) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) return "Enter a name";
        if (n.contains("/") || n.contains("\\") || n.equals(".") || n.equals("..")) return "Invalid name";
        if (getLibraryDir(n).exists()) return "A library with this name already exists";
        return null;
    }

    /** Every project's local_library file (data/<scId>/local_library). */
    private static List<File> allProjectLibraryFiles() {
        List<File> out = new ArrayList<>();
        File[] projects = new File(SketchwarePaths.getRootPath(), "data").listFiles();
        if (projects == null) return out;
        for (File project : projects) {
            File f = new File(project, "local_library");
            if (f.isFile()) out.add(f);
        }
        return out;
    }

    /**
     * Renames the library folder and updates every project that uses it (paths in the project lists point at the
     * folder, so the entries are rebuilt with {@link #createLibraryMap}).
     */
    public static boolean renameLibrary(String oldName, String newName) {
        File from = getLibraryDir(oldName);
        File to = getLibraryDir(newName.trim());
        if (!from.isDirectory() || to.exists() || !from.renameTo(to)) return false;
        for (File f : allProjectLibraryFiles()) {
            String content = readFile(f.getAbsolutePath());
            if (content.isEmpty() || !content.contains(oldName)) continue;
            ArrayList<HashMap<String, Object>> list;
            try {
                list = new Gson().fromJson(content, Helper.TYPE_MAP_LIST);
            } catch (Exception e) {
                continue;
            }
            if (list == null) continue;
            boolean changed = false;
            for (int i = 0; i < list.size(); i++) {
                Object name = list.get(i).get("name");
                if (name != null && oldName.equals(name.toString())) {
                    Object dependency = list.get(i).get("dependency");
                    list.set(i, createLibraryMap(newName.trim(), dependency == null ? null : dependency.toString()));
                    changed = true;
                }
            }
            if (changed) writeFile(f.getAbsolutePath(), new Gson().toJson(list));
        }
        return true;
    }

    /**
     * Rebuilds the entry of a library in every project that uses it (after its files changed: a classes.jar / DEX /
     * res / manifest that wasn't there when the project enabled it gets its path).
     */
    public static void refreshLibraryInProjects(String name) {
        for (File f : allProjectLibraryFiles()) {
            String content = readFile(f.getAbsolutePath());
            if (content.isEmpty() || !content.contains(name)) continue;
            ArrayList<HashMap<String, Object>> list;
            try {
                list = new Gson().fromJson(content, Helper.TYPE_MAP_LIST);
            } catch (Exception e) {
                continue;
            }
            if (list == null) continue;
            boolean changed = false;
            for (int i = 0; i < list.size(); i++) {
                Object entryName = list.get(i).get("name");
                if (entryName != null && name.equals(entryName.toString())) {
                    Object dependency = list.get(i).get("dependency");
                    HashMap<String, Object> fresh = createLibraryMap(name, dependency == null ? null : dependency.toString());
                    if (!fresh.equals(list.get(i))) {
                        list.set(i, fresh);
                        changed = true;
                    }
                }
            }
            if (changed) writeFile(f.getAbsolutePath(), new Gson().toJson(list));
        }
    }

    /** Deletes one library and removes it from the given project's list (null = no project). */
    public static void deleteLibrary(String name, String scId, ArrayList<HashMap<String, Object>> projectUsedLibs) {
        deleteFile(localLibsPath.concat(name));
        if (projectUsedLibs != null && scId != null) {
            projectUsedLibs.removeIf(map -> map.get("name") != null && name.equals(map.get("name").toString()));
            rewriteLocalLibFile(scId, new Gson().toJson(projectUsedLibs));
        }
    }
}
