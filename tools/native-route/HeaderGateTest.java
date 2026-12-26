import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;

public class HeaderGateTest {
    public static void main(String[] args) throws Exception {
        String salt="0123456789abcdef0123456789abcdef";
        String name="DemoOwner";
        StringBuilder pin=new StringBuilder(salt);
        for (byte b:MessageDigest.getInstance("SHA-256").digest((salt+name).getBytes(StandardCharsets.UTF_8)))
            pin.append(String.format("%02x",b&255));
        assert HeaderGate.exact(name,pin.toString());
        for(String bad:new String[]{"demoowner","DemoOwner(2)","DemoOwner ","Demo…","",null})
            assert !HeaderGate.exact(bad,pin.toString());
        assert !HeaderGate.exact(name,"");
        assert HeaderGate.toolbar(200,120,900,240);
        assert !HeaderGate.toolbar(200,120,900,280);
        assert !HeaderGate.toolbar(200,310,900,410);
        assert HeaderGate.candidate(1,1,1,1,false);
        assert !HeaderGate.candidate(2,1,1,1,false);
        assert !HeaderGate.candidate(1,1,1,0,false);
        assert !HeaderGate.candidate(1,1,1,1,true);
        assert !HeaderGate.candidate(1,0,1,1,false);
        assert !HeaderGate.candidate(1,1,2,1,false);
        System.out.println("17 checks passed");
    }
}
