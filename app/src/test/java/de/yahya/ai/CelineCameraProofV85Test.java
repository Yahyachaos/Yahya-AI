package de.yahya.ai;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
public class CelineCameraProofV85Test {
    static final String N="0123456789abcdef0123456789abcdef";
    static int checks;
    static void check(boolean v) { if(!v) throw new AssertionError("check "+checks); checks++; }
    static String repeat9(int n) { char[] c=new char[n]; java.util.Arrays.fill(c,'9'); return new String(c); }
    static byte[] b(String s){ return s.getBytes(StandardCharsets.US_ASCII); }
    static void reject(String s){ try { CelineCameraProofV85.parse(b(s)); throw new AssertionError("accepted "+s); } catch(IllegalArgumentException expected){ checks++; } }
    public static void main(String[] args) throws Exception {
        CelineCameraProofV85.Request r=CelineCameraProofV85.parse(b(N+" CALL 9.0")); check(r.call && r.requested.equals("9.0") && r.apply(1,.55f,4.6f)==4.6f);
        check(CelineCameraProofV85.parse(b(N+" HOME observe")).apply(.7f,.55f,4.6f)==.7f);
        check(CelineCameraProofV85.parse(b(N+" HOME 0.1")).apply(1,.55f,4.6f)==.55f);
        check(CelineCameraProofV85.parse(b(N+" CALL 1.01")).apply(1,.55f,4.6f)==1.01f);
        for(String s:new String[]{"",N+" CALL NaN",N+" CALL Infinity",N+" CALL 1.2\n",N+" CALL 1.2 extra",N+"  CALL 1.2",N+" OTHER 1.2",N+" CALL 1e4",N+" CALL "+repeat9(80),N+" CALL "+repeat9(100),"x CALL 1.0"}) reject(s);
        File dir=Files.createTempDirectory("camera-proof-test").toFile();
        Path p=new File(dir,CelineCameraProofV85.FILE).toPath(); check(CelineCameraProofV85.claim(dir)==null);
        Files.write(p,b(N+" CALL 1.2")); check(CelineCameraProofV85.claim(dir).zoom==1.2f); check(!Files.exists(p));
        Files.write(p,b(N+" HOME observe")); check(!CelineCameraProofV85.claim(dir).call); check(dir.list().length==0); Files.delete(dir.toPath());
        System.out.println("PASS "+checks+" checks (JVM, not Android)");
    }
}
