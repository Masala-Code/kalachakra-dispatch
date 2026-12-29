package io.kalachakra.dispatch.executor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Fixed command selected by trusted local configuration, never by API-provided shell text. */
public final class CommandJobHandler implements JobHandler {
    private static final Logger LOG=LoggerFactory.getLogger(CommandJobHandler.class);
    private final List<String> argv;
    private final Duration timeout;
    public CommandJobHandler(List<String> argv,Duration timeout){
        this.argv=List.copyOf(argv);this.timeout=Objects.requireNonNull(timeout);
        if(argv.isEmpty()||argv.getFirst().isBlank()||timeout.isZero()||timeout.isNegative())
            throw new IllegalArgumentException("Command and positive timeout required");
    }
    @Override public String execute(Context context)throws Exception{
        var builder=new ProcessBuilder(argv).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().put("NATIVECRON_EXECUTION_ID",context.executionId());
        builder.environment().put("NATIVECRON_ATTEMPT",Integer.toString(context.attempt()));
        var process=builder.start();
        try{
            process.getOutputStream().close();
            if(!process.waitFor(timeout.toMillis(),TimeUnit.MILLISECONDS)){LOG.debug("command_timeout executionId={} attempt={} timeoutMs={}",context.executionId(),context.attempt(),timeout.toMillis());throw new java.util.concurrent.TimeoutException("Command timeout");}
            if(process.exitValue()!=0){LOG.debug("command_nonzero_exit executionId={} attempt={} exitCode={}",context.executionId(),context.attempt(),process.exitValue());throw new IllegalStateException("Nonzero process exit");}
            return "Exit code 0";
        }finally{
            if(process.isAlive()){
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
        }
    }
}
