package local.flowtv.player;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

class Receive {
    static BufferedReader input=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.US_ASCII));
    static LaunchLink receive(TrustStore trust) throws Exception {
        return LaunchLink.parse(input.readLine(),System.currentTimeMillis(),trust,true);
    }
    public static void main(String[] args) throws Exception {
        File dir=new File(args[0]);
        File storage=new File(dir,"binding");
        TrustStore trust=new TrustStore(new DurableTrust(storage));
        System.out.println("ready");
        Enrollment task=new Enrollment(receive(trust),trust);
        FutureTask<Boolean> result=new FutureTask<>(()->{try{task.run();}catch(Exception e){System.exit(1);}return true;});
        new Thread(result).start();
        task.confirm(receive(trust));
        if(!result.get())throw new AssertionError();
        System.out.println("bound");
        TrustStore fresh=new TrustStore(new DurableTrust(storage));
        LaunchLink link=receive(fresh);
        ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor();
        RemoteRequest request=new RemoteRequest(timer);
        StartReceipt receipt=new StartReceipt(()->TimeUnit.NANOSECONDS.toMillis(System.nanoTime()));
        try(SourceSpec source=SourceSpec.resolve(link,fresh.proof(link),dir,request,receipt::remaining)){
            if(source.length!=700000||source.start!=4200000||source.end!=27840000||!source.url.startsWith(link.base()))throw new AssertionError();
            source.heartbeat(new RemoteRequest(timer));
            System.out.println("resolved");
            if(!"start".equals(input.readLine()))throw new AssertionError();
            source.started(new RemoteRequest(timer));
            System.out.println("started");
            source.notification(new RemoteRequest(timer)).close();
        }finally{
            timer.shutdownNow();
            if(!timer.awaitTermination(5,TimeUnit.SECONDS))throw new AssertionError();
        }
        System.out.println("stopped");
    }
}
