package pro.sketchware.importer;

import a.a.a.*;
import com.besome.sketch.beans.ProjectFileBean;
import java.util.*;

/** Do not switch jC's global open project merely to preview another project's update/report. */
public final class ImportProjectAccess {
    private ImportProjectAccess(){}
    public static eC model(String sc){
        if(jC.a!=null&&sc.equals(jC.a.a))return jC.a;
        eC dm=new eC(sc);if(dm.d())dm.h();else dm.g();
        java.io.File recovery=new java.io.File(wq.a(sc),"logic"),main=new java.io.File(wq.b(sc),"logic");
        java.io.File source=recovery.isFile()?recovery:main;
        if(source.isFile())try{
            eC loaded=LogicOnlyProjectSave.read(sc,source);
            dm.d=loaded.d;dm.e=loaded.e;dm.f=loaded.f;dm.g=loaded.g;dm.h=loaded.h;dm.i=loaded.i;
        }catch(java.io.IOException error){throw new IllegalStateException(error.getMessage(),error);}
        return dm;
    }
    public static List<ProjectFileBean> files(String sc){
        if(jC.b!=null&&sc.equals(jC.b.e))return new ArrayList<>(jC.b.b());
        hC files=new hC(sc);files.i();return new ArrayList<>(files.b());
    }
}
