import com.owlshare.core.*;
import java.io.File;
import java.net.*;
import java.util.*;

/** The engine on a plain JVM, for tests. */
public class JvmEnv implements Env {
    final File data, save; final String name, type;
    public volatile long limit = Long.MAX_VALUE;
    public JvmEnv(String dir, String name, String type) {
        data = new File(dir, "data"); save = new File(dir, "OWLSHARE"); data.mkdirs(); save.mkdirs();
        this.name = name; this.type = type;
    }
    static String kind(String n) {
        if (n.startsWith("p2p") || n.startsWith("ap")) return Net.DIRECT;
        if (n.startsWith("usb") || n.startsWith("rndis")) return Net.USB;
        if (n.startsWith("eth")) return Net.WIRE;
        return Net.WIFI;
    }
    public List<Net> nets() {
        ArrayList<Net> l = new ArrayList<Net>();
        try {
            for (NetworkInterface i : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!i.isUp() || i.isLoopback()) continue;
                for (InterfaceAddress a : i.getInterfaceAddresses()) if (a.getAddress() instanceof Inet4Address) l.add(new Net(i.getName(), kind(i.getName()), a.getAddress(), a.getNetworkPrefixLength()));
            }
        } catch (SocketException e) { }
        return l;
    }
    public void bind(Socket s, Net v) throws java.io.IOException { s.bind(new InetSocketAddress(v.addr, 0)); }
    public File data() { return data; }
    public File save() { return save; }
    public long maxFile(File f) { return limit; }
    public String name() { return name; }
    public String type() { return type; }
    public String os() { return "test"; }
    public void arrived(List<File> t) { }
    public void extra(Link l, Json.Obj m) { }
    public void changed() { }
}
