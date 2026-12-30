import com.owlshare.core.*;
import java.io.*;
import java.util.*;

/** Find DIR : answers searches, one a line, driven by the tests. */
public class Find {
    public static void main(final String[] a) throws Exception {
        Finder f = new Finder(new Finder.Places() {
            public List<File> drives() { return Collections.singletonList(new File(a[0])); }
            public void quick(File d, Finder.Out o) { }
            public void more(Finder.Out o) { }
            public long plays(String p) { return 0; }
        });
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, "UTF-8"));
        PrintStream out = new PrintStream(System.out, true, "UTF-8");
        for (String l; (l = in.readLine()) != null; ) out.println(Json.write(f.find(Json.parseObj(l), Collections.<String>emptySet())));
    }
}
