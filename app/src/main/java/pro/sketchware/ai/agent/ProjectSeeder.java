package pro.sketchware.ai.agent;

import android.content.Context;

import androidx.annotation.Nullable;

import com.besome.sketch.beans.ProjectFileBean;
import com.besome.sketch.beans.ProjectLibraryBean;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.StringReader;
import java.util.LinkedHashMap;
import java.util.Map;

import a.a.a.hC;
import a.a.a.iC;
import a.a.a.jC;

/**
 * Fills a brand-new project (Create project page): starter screens written as Android XML layouts and Java code
 * (converted into Designer views and real blocks by the same bridge the AI Agent uses), a drawer, and the AppCompat /
 * Material 3 / Firebase switches of the Library Manager. Nothing is added to the project history.
 */
public final class ProjectSeeder {

    /** What to put into the project. */
    public static final class Plan {
        /** {@code main.xml}, {@code home.xml}, {@code _drawer_main.xml} → Android XML layout. A new name = a new screen. */
        public final Map<String, String> layouts = new LinkedHashMap<>();
        /** {@code MainActivity.java}, {@code HomeActivity.java} → Java code that becomes blocks. */
        public final Map<String, String> blocks = new LinkedHashMap<>();
        /** The main screen gets the navigation drawer ({@code _drawer_main.xml}). */
        public boolean drawer;
        /** AppCompat & Design (null = unchanged). Material 3, Firebase and the drawer turn it on. */
        @Nullable
        public Boolean appCompat;
        public boolean material3;
        public boolean dynamicColors;
        /** "DayNight", "Light" or "Dark" (Material 3 only). */
        public String theme = "DayNight";
        public boolean firebase;

        public boolean touchesScreens() {
            return !layouts.isEmpty() || !blocks.isEmpty() || drawer;
        }

        public boolean touchesLibraries() {
            return appCompat != null || material3 || firebase || drawer;
        }

        public boolean isEmpty() {
            return !touchesScreens() && !touchesLibraries();
        }
    }

    private ProjectSeeder() {
    }

    /**
     * Applies the plan. Background thread.
     *
     * @return null if everything was converted, else the problems (the rest is applied anyway)
     */
    @Nullable
    public static String apply(Context context, String scId, Plan plan) throws IOException {
        if (plan.isEmpty()) return null;
        File data = AgentWorkspace.dataDir(scId);
        if (!data.isDirectory() && !data.mkdirs()) throw new IOException("Can't create " + data);
        // a new project has no data files until it's saved once: write the defaults Sketchware would load
        File fileData = new File(data, "file");
        if (!fileData.isFile()) {
            StringBuffer sb = new StringBuffer();
            new hC(scId).a(sb);
            writeEncrypted(fileData, sb.toString());
        }
        File libraryData = new File(data, "library");
        if (!libraryData.isFile()) {
            StringBuffer sb = new StringBuffer();
            new iC(scId).a(sb);
            writeEncrypted(libraryData, sb.toString());
        }

        AgentWorkspace ws = AgentWorkspace.prepareQuiet(context, scId);
        File dir = ws.dir;
        try {
            boolean compat = Boolean.TRUE.equals(plan.appCompat) || plan.material3 || plan.firebase || plan.drawer;
            if (plan.touchesLibraries()) {
                File library = new File(dir, "library");
                iC libraries = new iC(scId);
                String text = AgentWorkspace.read(library);
                if (!text.trim().isEmpty()) {
                    try (BufferedReader reader = new BufferedReader(new StringReader(text))) {
                        libraries.a(reader);
                    }
                }
                ProjectLibraryBean compatBean = libraries.c();
                if (compat) {
                    compatBean.useYn = ProjectLibraryBean.LIB_USE_Y;
                } else if (Boolean.FALSE.equals(plan.appCompat)) {
                    compatBean.useYn = ProjectLibraryBean.LIB_USE_N;
                }
                if (compatBean.configurations == null) compatBean.configurations = new java.util.HashMap<>();
                compatBean.configurations.put("material3", plan.material3);
                compatBean.configurations.put("dynamic_colors", plan.material3 && plan.dynamicColors);
                compatBean.configurations.put("theme", plan.material3 ? plan.theme : "DayNight");
                libraries.b(compatBean);
                if (plan.firebase) {
                    ProjectLibraryBean firebase = libraries.d();
                    firebase.useYn = ProjectLibraryBean.LIB_USE_Y;
                    libraries.c(firebase);
                }
                StringBuffer sb = new StringBuffer();
                libraries.a(sb);
                AgentWorkspace.write(library, sb.toString());
            }
            if (plan.drawer) {
                File file = new File(dir, "file");
                hC files = new hC(scId);
                String text = AgentWorkspace.read(file);
                if (!text.trim().isEmpty()) {
                    try (BufferedReader reader = new BufferedReader(new StringReader(text))) {
                        files.a(reader);
                    }
                }
                for (ProjectFileBean screen : files.b()) {
                    if ("main".equals(screen.fileName)) {
                        screen.options |= ProjectFileBean.OPTION_ACTIVITY_DRAWER | ProjectFileBean.OPTION_ACTIVITY_TOOLBAR;
                    }
                }
                String drawerName = ProjectFileBean.getDrawerName("main");
                boolean exists = false;
                for (ProjectFileBean view : files.c()) {
                    if (drawerName.equals(view.fileName)) exists = true;
                }
                if (!exists) files.a(ProjectFileBean.PROJECT_FILE_TYPE_DRAWER, drawerName);
                StringBuffer sb = new StringBuffer();
                files.a(sb);
                AgentWorkspace.write(file, sb.toString());
            }
            for (Map.Entry<String, String> layout : plan.layouts.entrySet()) {
                AgentWorkspace.write(new File(dir, AgentDesignBridge.LAYOUTS + "/" + layout.getKey()), layout.getValue());
            }
            for (Map.Entry<String, String> source : plan.blocks.entrySet()) {
                AgentWorkspace.write(new File(dir, AgentDesignBridge.BLOCKS + "/" + source.getKey()), source.getValue());
            }
            String problems = ws.validate();
            ws.apply(context);
            // the editor's cached copies of another load of this project
            if ((jC.d != null && scId.equals(jC.d.a)) || (jC.b != null && scId.equals(jC.b.e))) jC.a();
            return problems;
        } finally {
            AgentWorkspace.deleteRecursive(dir);
        }
    }

    private static void writeEncrypted(File target, String plain) throws IOException {
        byte[] bytes = AgentWorkspace.encrypt(plain);
        try (OutputStream out = new FileOutputStream(target)) {
            out.write(bytes);
        }
    }
}
