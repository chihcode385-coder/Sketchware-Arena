package pro.sketchware.importer;

import a.a.a.*;
import com.besome.sketch.beans.ProjectFileBean;
import java.util.*;

/** Do not switch jC's global open project merely to preview another project's update/report. */
public final class ImportProjectAccess {
    private ImportProjectAccess(){}
    public static eC model(String sc){
        if(jC.a!=null&&sc.equals(jC.a.a))return jC.a;
        eC dm=new eC(sc);dm.g();dm.e();return dm;
    }
    public static List<ProjectFileBean> files(String sc){
        if(jC.b!=null&&sc.equals(jC.b.e))return new ArrayList<>(jC.b.b());
        hC files=new hC(sc);files.i();return new ArrayList<>(files.b());
    }
}
