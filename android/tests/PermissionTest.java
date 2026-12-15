package local.flowtv.player;

public final class PermissionTest {
    static void require(boolean valid) {if (!valid) throw new AssertionError();}
    public static void main(String[] args) {
        NetworkAccess access = new NetworkAccess();
        require(access.check(34,false,true,100,150) == NetworkAccess.Step.CONTINUE);
        require(access.check(37,true,true,100,150) == NetworkAccess.Step.CONTINUE);
        require(access.check(37,false,false,100,150) == NetworkAccess.Step.DENY);
        require(access.check(37,false,true,100,150) == NetworkAccess.Step.REQUEST);
        require(access.check(37,false,true,101,150) == NetworkAccess.Step.DENY);
        require(!access.result(false,110));
        require(!access.result(true,111));
        require(access.check(37,false,true,120,160) == NetworkAccess.Step.REQUEST);
        require(!access.result(true,160));
        require(access.check(37,false,true,161,190) == NetworkAccess.Step.REQUEST);
        require(access.result(true,180));
        require(!access.result(true,181));
        require(access.check(37,false,true,190,190) == NetworkAccess.Step.DENY);
        System.out.println("PermissionTest passed");
    }
}
