package local.flowtv.player;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.File;
import java.net.ProtocolException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

class Receive {
    static BufferedReader input=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.US_ASCII));
    static LaunchLink receive(TrustStore trust) throws Exception {
        return LaunchLink.parse(input.readLine(),System.currentTimeMillis(),trust,true);
    }
    private static void invalidReply(SourceSpec source,ScheduledExecutorService timer,
                                     ScheduledExecutorService signals) throws Exception {
        AtomicLong clock = new AtomicLong();
        try (StartReceipt receipt = new StartReceipt(clock::get)) {
            FutureTask<Boolean> result = new FutureTask<>(() -> {
                try {
                    source.started(new RemoteRequest(timer),receipt);
                    return false;
                } catch (ProtocolException expected) {
                    return true;
                }
            });
            signals.execute(result);
            if (!"expire".equals(input.readLine())) throw new AssertionError();
            clock.set(45000);
            System.out.println("expired");
            if (!result.get(3,TimeUnit.SECONDS)) throw new AssertionError("invalid state accepted");
            System.out.println("denied");
        }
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
        ScheduledExecutorService signals=Executors.newSingleThreadScheduledExecutor();
        RemoteRequest request=new RemoteRequest(timer);
        AtomicLong origin = new AtomicLong(System.nanoTime());
        boolean replay = args.length == 2 && "budget".equals(args[1]);
        AtomicLong clock = new AtomicLong();
        StartReceipt receipt = new StartReceipt(() -> replay ? clock.get()
                : TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-origin.get()));
        FutureTask<Boolean> advance = new FutureTask<>(() -> {
            if (!"advance".equals(input.readLine())) return false;
            clock.set(4000);
            System.out.println("advanced");
            return true;
        });
        if (replay) signals.execute(advance);
        try(SourceSpec source=SourceSpec.resolve(link,fresh.proof(link),dir,request,receipt)){
            if(source.length!=700000||source.start!=4200000||source.end!=27840000||!source.url.startsWith(link.base()))throw new AssertionError();
            if (!"été — 試験 #1!.mkv".equals(source.title)) throw new AssertionError("incorrect movie title");
            if (replay) {
                if (!advance.get(5,TimeUnit.SECONDS)) throw new AssertionError();
                System.out.println(receipt.remaining());
            }
            source.heartbeat(new RemoteRequest(timer),receipt);
            System.out.println("resolved");
            String command=input.readLine();
            if (command == null) throw new AssertionError();
            if ("invalid".equals(command)) {
                invalidReply(source,timer,signals);
            } else {
                notifyStart(command,source,receipt,timer,signals,origin);
            }
            boolean completed = "start".equals(command) && args.length == 2 && "none".equals(args[1]);
            if(!"closed".equals(command))source.notification(new RemoteRequest(timer),completed).close();
        }finally{
            receipt.close();
            signals.shutdownNow();
            timer.shutdownNow();
            if(!signals.awaitTermination(5,TimeUnit.SECONDS))throw new AssertionError();
            if(!timer.awaitTermination(5,TimeUnit.SECONDS))throw new AssertionError();
        }
        System.out.println("stopped");
    }

    private static void notifyStart(String command,SourceSpec source,StartReceipt receipt,
                                    ScheduledExecutorService timer,ScheduledExecutorService signals,
                                    AtomicLong origin) throws Exception {
        boolean closed="closed".equals(command);
        boolean pending="pending".equals(command);
        if("late".equals(command)||closed||pending||"reordered".equals(command))
            origin.set(System.nanoTime()-TimeUnit.MILLISECONDS.toNanos(44800));
        else if(!"start".equals(command)&&!"budget".equals(command))throw new AssertionError();
        RemoteRequest announcement=new RemoteRequest(timer);
        ArrayBlockingQueue<String> outcome=new ArrayBlockingQueue<>(1);
        receipt.start(signals,() -> {
            source.checkSender(new RemoteRequest(timer),receipt);
            outcome.add("available");
        },() -> {
            try {
                source.started(announcement,receipt);
            } catch (java.io.IOException error) {
                if (closed||pending) origin.set(System.nanoTime()-TimeUnit.MILLISECONDS.toNanos(closed ? 64200 : 63000));
                throw error;
            }
            outcome.add("started");
        },()->outcome.add("failed"));
        String resultName=outcome.poll(12,TimeUnit.SECONDS);
        if(resultName==null)throw new AssertionError();
        if ("start".equals(command) && "started".equals(resultName))
            source.reconnect(new RemoteRequest(timer));
        System.out.println(resultName);
    }
}
