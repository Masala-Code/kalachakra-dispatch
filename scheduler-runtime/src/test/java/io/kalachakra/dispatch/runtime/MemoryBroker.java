package io.kalachakra.dispatch.runtime;

import io.kalachakra.dispatch.transport.Broker;
import java.util.*;
import java.util.concurrent.*;

final class MemoryBroker implements Broker {
    final Map<String,ConcurrentLinkedQueue<String>> queues=new ConcurrentHashMap<>();
    volatile boolean fail;
    public void publish(String queue,String id){
        if(fail)throw new IllegalStateException("Simulated outage");
        queues.computeIfAbsent(queue,q->new ConcurrentLinkedQueue<>()).add(id);
    }
    public Optional<Delivery> receive(String queue){
        var items=queues.computeIfAbsent(queue,q->new ConcurrentLinkedQueue<>());
        String id=items.poll();if(id==null)return Optional.empty();
        return Optional.of(new Delivery(){
            boolean settled;
            public String executionId(){return id;}
            public void ack(){settled=true;}
            public void defer(){publish(queue,id);settled=true;}
            public void deadLetter(){publish(queue+".dlq",id);settled=true;}
            public void close(){if(!settled)items.add(id);}
        });
    }
    public void close(){}
}
