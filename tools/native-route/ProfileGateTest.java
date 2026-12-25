public class ProfileGateTest {
    public static void main(String[] args){
        assert ProfileGate.chat(1,1,1,0,0);
        assert ProfileGate.chat(1,1,0,3,0);
        assert !ProfileGate.chat(1,1,0,0,0);
        assert !ProfileGate.chat(1,1,1,1,1);
        assert !ProfileGate.chat(1,1,2,0,0);
        assert !ProfileGate.chat(1,0,1,0,0);
        assert !ProfileGate.chat(2,1,1,0,0);
        assert ProfileGate.info(true,false,1);
        assert !ProfileGate.info(false,false,1);
        assert !ProfileGate.info(true,true,1);
        assert !ProfileGate.info(true,false,2);
        assert !ProfileGate.info(true,false,0);
        assert "Demo_123".equals(ProfileGate.inline("微信号：Demo_123"));
        assert "Demo_123".equals(ProfileGate.inline("ID: Demo_123"));
        assert ProfileGate.inline("昵称：Demo_123")==null;
        assert ProfileGate.inline("ID: 123456")==null;
        assert ProfileGate.label("微信号");
        assert ProfileGate.label("ID");
        assert !ProfileGate.label("名字");
        assert "Demo".equals(ProfileGate.avatar("Demo头像"));
        assert ProfileGate.avatar("Demo")==null;
        System.out.println("21 profile checks passed");
    }
}
