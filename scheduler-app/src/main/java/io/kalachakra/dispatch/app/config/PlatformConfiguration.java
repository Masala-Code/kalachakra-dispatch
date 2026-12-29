package io.kalachakra.dispatch.app.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.kalachakra.dispatch.persistence.PlatformStore;
import java.time.Duration;
import javax.sql.DataSource;
import org.springframework.context.annotation.*;
import org.springframework.beans.factory.annotation.Value;

@Configuration
public class PlatformConfiguration {
    private static final Logger LOG=LoggerFactory.getLogger(PlatformConfiguration.class);
    @Bean PlatformStore platformStore(DataSource ds,
        @Value("${kalachakra.initialize-h2}") boolean initialize,
        @Value("${kalachakra.misfire-grace-seconds}") long grace)throws Exception{
        var store=new PlatformStore(ds,Duration.ofSeconds(grace));
        if(initialize) store.initializeH2();
        LOG.info("platform_store_initialized initializeH2={} misfireGraceSeconds={}",initialize,grace);
        return store;
    }
}
