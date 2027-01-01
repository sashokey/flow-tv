package local.flowtv.player;

public final class LifetimeTest {
    static void require(boolean valid) {if (!valid) throw new AssertionError();}
    public static void main(String[] args) {
        testInterruptedPlayback();
        testPausedInterruption();
        failedSelection(false);
        failedSelection(true);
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

    private static void failedSelection(boolean restored) {
        Lifetime life=new Lifetime();
        life.visible(true);
        life.surface(true);
        life.replace();
        int old=life.start();
        life.surface(false);
        if(restored){
            life.surface(true);
            require(life.start()!=old);
        }
        require(!life.complete(old));
        require(life.endSelection());
        require(!life.endSelection() && !life.running());
        life.surface(true);
        require(life.start()==0);
        life.replace();
        require(life.start()!=0);
    }

    private static void testPausedInterruption() {
        Lifetime life = new Lifetime();
        life.visible(true);
        life.surface(true);
        life.replace();
        int id = life.start();
        require(!life.deferred(id));
        require(life.defer(id) && life.running() && life.deferred(id));
        require(life.restart(id));
        int next = life.start();
        require(!life.deferred(id) && !life.deferred(next) && !life.defer(id));
        require(life.retryDelay(next,0)==500);
        require(life.defer(next));
        life.replace();
        require(!life.deferred(next));
    }

    private static void testInterruptedPlayback() {
        Lifetime life = new Lifetime();
        life.visible(true);
        life.surface(true);
        life.replace();
        int id = life.start();
        for (int i=0;i<3;i++) {
            long delay=life.retryDelay(id,12000000);
            require(delay>0 && delay<=4000);
            require(life.restart(id));
            int previous=id;
            id=life.start();
            require(id!=0 && !life.restart(previous) && life.retryDelay(previous,0)==0);
        }
        require(life.retryDelay(id,12000000)==0);
        require(life.retryDelay(id,32000000)>0);
        life.surface(false);
        require(!life.restart(id));
        life.surface(true);
        id=life.start();
        life.replace();
        require(!life.restart(id));
        id=life.start();
        require(life.retryDelay(id,0)>0);
        require(life.complete(id) && !life.restart(id) && life.start()==0);
    }
}
