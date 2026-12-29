package io.kalachakra.dispatch.transport;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.rabbitmq.client.Channel;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** Spring AMQP adapter: independent durable routes, confirmed transfers and push consumers. */
public final class RabbitBroker implements Broker {
    private static final Logger LOG=LoggerFactory.getLogger(RabbitBroker.class);
    private final CachingConnectionFactory connections;
    private final RabbitTemplate template;
    private final RabbitAdmin admin;
    private final boolean quorum;
    private final Set<String> routes=ConcurrentHashMap.newKeySet();
    private final Set<String> retryRoutes=ConcurrentHashMap.newKeySet();
    private SimpleMessageListenerContainer listener;

    public RabbitBroker(String uri,boolean quorum)throws Exception{
        var nativeFactory=new com.rabbitmq.client.ConnectionFactory();
        nativeFactory.setUri(uri);
        if("amqps".equalsIgnoreCase(java.net.URI.create(uri).getScheme())){
            nativeFactory.useSslProtocol(javax.net.ssl.SSLContext.getDefault());
            nativeFactory.enableHostnameVerification();
        }
        nativeFactory.setAutomaticRecoveryEnabled(false); // Spring owns recovery
        nativeFactory.setConnectionTimeout(5000);
        nativeFactory.setHandshakeTimeout(5000);
        nativeFactory.setRequestedHeartbeat(15);
        connections=new CachingConnectionFactory(nativeFactory);
        connections.setChannelCacheSize(64);
        connections.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        connections.setPublisherReturns(true);
        template=new RabbitTemplate(connections);
        template.setMandatory(true);
        template.setUsePublisherConnection(true);
        admin=new RabbitAdmin(connections);
        admin.setRedeclareManualDeclarations(true);
        admin.afterPropertiesSet();
        this.quorum=quorum;
        LOG.info("broker_adapter_initialized quorum={} confirmations=true mandatory=true",quorum);
    }

    private static void validate(String queue){
        if(queue==null||!queue.matches("kalachakra\\.[A-Za-z0-9_-]{1,63}\\.[A-Za-z0-9_-]{1,63}"))
            throw new IllegalArgumentException("Invalid execution queue");
    }

    private static String exchangeFor(String queue){
        return queue.substring(0,queue.lastIndexOf('.'))+".dispatch";
    }

    private QueueBuilder durable(String name){
        var builder=QueueBuilder.durable(name);
        if(quorum)builder.quorum();else builder.withArgument("x-queue-type","classic");
        return builder;
    }

    private QueueBuilder deadLettering(QueueBuilder builder,String exchange,String destination){
        builder.deadLetterExchange(exchange).deadLetterRoutingKey(destination);
        if(quorum)builder.withArgument("x-dead-letter-strategy","at-least-once").overflow(QueueBuilder.Overflow.rejectPublish);
        return builder;
    }

    private void declare(Queue queue,DirectExchange exchange){
        admin.declareQueue(queue);
        admin.declareBinding(BindingBuilder.bind(queue).to(exchange).with(queue.getName()));
    }

    private synchronized void ensureRoute(String queue){
        validate(queue);
        if(routes.contains(queue))return;
        var exchange=new DirectExchange(exchangeFor(queue),true,false);
        admin.declareExchange(exchange);
        declare(durable(queue+".dlq").build(),exchange);
        var execution=deadLettering(durable(queue),exchange.getName(),queue+".dlq");
        // Explicit business/poison outcomes go to DLQ; infrastructure requeues are not attempts.
        if(quorum)execution.withArgument("x-delivery-limit",-1);
        declare(execution.build(),exchange);
        routes.add(queue);
        LOG.info("broker_route_provisioned queue={} exchange={} quorum={}",queue,exchange.getName(),quorum);
    }

    private synchronized void ensureRetry(String queue,Duration delay){
        ensureRoute(queue);
        if(retryRoutes.contains(queue))return;
        var retry=deadLettering(durable(queue+".retry"),exchangeFor(queue),queue).ttl(Math.toIntExact(delay.toMillis()));
        declare(retry.build(),new DirectExchange(exchangeFor(queue),true,false));
        retryRoutes.add(queue);
        LOG.info("broker_retry_route_provisioned queue={} retryDelayMs={}",queue+".retry",delay.toMillis());
    }

    private static String logId(String id){return id!=null&&id.matches("[A-Za-z0-9_-]{1,64}")?id:"<invalid>";}

    private void confirmed(String queue,String routingKey,String id)throws Exception{
        var props=new MessageProperties();
        props.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        props.setMessageId(id);
        props.setContentType(MessageProperties.CONTENT_TYPE_TEXT_PLAIN);
        var correlation=new CorrelationData(UUID.randomUUID().toString());
        template.send(exchangeFor(queue),routingKey,new Message(id.getBytes(StandardCharsets.UTF_8),props),correlation);
        var confirm=correlation.getFuture().get(10,TimeUnit.SECONDS);
        if(!confirm.ack()||correlation.getReturned()!=null){
            LOG.debug("broker_publish_not_confirmed executionId={} routingKey={} ack={} returned={}",logId(id),routingKey,confirm.ack(),correlation.getReturned()!=null);
            throw new IllegalStateException("RabbitMQ rejected or returned publication to "+routingKey);
        }
        LOG.debug("broker_publish_confirmed executionId={} routingKey={}",logId(id),routingKey);
    }

    @Override public void publish(String queue,String executionId)throws Exception{
        try{ensureRoute(queue);confirmed(queue,queue,executionId);}
        catch(Exception error){routes.remove(queue);throw error;}
    }

    @FunctionalInterface public interface DeliveryHandler { void handle(Delivery delivery)throws Exception; }

    /** One long-lived listener per executor process; one in-flight message per slot. */
    public synchronized void listen(String queue,int slots,Duration retryDelay,DeliveryHandler handler){
        if(listener!=null)throw new IllegalStateException("Listener already started");
        if(slots<1||slots>64||retryDelay.compareTo(Duration.ofSeconds(1))<0||retryDelay.compareTo(Duration.ofHours(24))>0)
            throw new IllegalArgumentException("Slots 1..64; retry delay 1..86400 seconds");
        ensureRetry(queue,retryDelay);
        var container=new SimpleMessageListenerContainer(connections);
        container.setQueueNames(queue);
        container.setConcurrentConsumers(slots);
        container.setMaxConcurrentConsumers(slots);
        container.setPrefetchCount(1);
        container.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        container.setDefaultRequeueRejected(true);
        container.setMissingQueuesFatal(false);
        container.setAmqpAdmin(admin);
        container.setShutdownTimeout(30_000);
        container.setMessageListener((ChannelAwareMessageListener)(message,channel)->{
            try(var delivery=new RabbitDelivery(queue,retryDelay,message,channel)){
                try{handler.handle(delivery);}
                catch(InterruptedException e){Thread.currentThread().interrupt();}
                catch(Exception e){
                    LOG.warn("broker_delivery_unsettled executionId={} queue={} errorType={}",logId(delivery.executionId()),queue,e.getClass().getSimpleName());
                    // Only a failed transport transfer backs off locally; normal retries free the slot.
                    try{Thread.sleep(1000);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
                }
            }
        });
        container.afterPropertiesSet();
        try{container.start();listener=container;LOG.info("broker_listener_started queue={} slots={} retryDelayMs={}",queue,slots,retryDelay.toMillis());}
        catch(RuntimeException e){LOG.error("broker_listener_start_failed queue={} errorType={}",queue,e.getClass().getSimpleName());container.destroy();throw e;}
    }

    private final class RabbitDelivery implements Delivery {
        private final String queue,id;
        private final Duration delay;
        private final Channel channel;
        private final long tag;
        private boolean settled;

        RabbitDelivery(String queue,Duration delay,Message message,Channel channel){
            this.queue=queue;this.delay=delay;this.channel=channel;
            id=new String(message.getBody(),StandardCharsets.UTF_8);
            tag=message.getMessageProperties().getDeliveryTag();
        }

        @Override public String executionId(){return id;}
        @Override public void ack()throws Exception{if(!settled){channel.basicAck(tag,false);settled=true;LOG.debug("broker_delivery_ack executionId={} queue={}",logId(id),queue);}}
        @Override public void defer()throws Exception{
            if(settled)return;
            try{ensureRetry(queue,delay);confirmed(queue,queue+".retry",id);}
            catch(Exception e){retryRoutes.remove(queue);routes.remove(queue);throw e;}
            ack();LOG.debug("broker_retry_transfer_confirmed executionId={} queue={} retryDelayMs={}",logId(id),queue,delay.toMillis());
        }
        @Override public void deadLetter()throws Exception{
            if(settled)return;
            try{ensureRoute(queue);confirmed(queue,queue+".dlq",id);}
            catch(Exception e){routes.remove(queue);throw e;}
            ack();LOG.info("broker_dlq_transfer_confirmed executionId={} queue={}",logId(id),queue);
        }
        @Override public void close()throws Exception{
            if(!settled&&channel.isOpen()){channel.basicNack(tag,false,true);settled=true;LOG.debug("broker_delivery_requeued executionId={} queue={}",logId(id),queue);}
        }
    }

    @Override public void close(){
        // Do not hold the topology monitor while waiting for in-flight callbacks.
        try{if(listener!=null){listener.stop();listener.destroy();}}
        finally{connections.destroy();LOG.info("broker_adapter_closed");}
    }
}
