package local.flowtv.player;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.FutureTask;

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
        try(SourceSpec source=SourceSpec.resolve(link,fresh.proof(link),dir)){
            if(source.length!=700000||source.start!=4200000||source.end!=27840000||!source.url.startsWith(link.base()))throw new AssertionError();
            source.heartbeat();
            System.out.println("resolved");
            if(!"start".equals(input.readLine()))throw new AssertionError();
            source.started();
            System.out.println("started");
        }
        System.out.println("stopped");
    }
}
