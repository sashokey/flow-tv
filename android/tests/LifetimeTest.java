package local.flowtv.player;

public final class LifetimeTest {
    static void require(boolean valid) {if (!valid) throw new AssertionError();}
    public static void main(String[] args) {
        Lifetime life = new Lifetime();
        life.replace();
        require(life.start()==0);
        life.visible(true);
        life.surface(true);
        int first = life.start();
        require(first>0 && life.start()==0);
        life.surface(false);
        require(!life.current(first));
        life.surface(true);
        int second = life.start();
        require(second!=first && life.current(second));
        life.replace();
        require(!life.current(second));
        int finalRun=life.start();
        require(!life.complete(second));
        require(life.complete(finalRun));
        require(!life.complete(finalRun) && life.start()==0);
        System.out.println("LifetimeTest passed");
    }
}
