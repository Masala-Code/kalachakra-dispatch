package io.kalachakra.dispatch.app.config;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.*;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.util.*;

/** Keep OpenAPI examples and behavior descriptions alongside the application, not in the domain. */
@Configuration
public class OpenApiConfiguration {
    private static final String SECURITY="tenantBearer";
    private static final String EVENT_SECURITY="eventBearer";
    private static final String UUID_EXAMPLE="12345678-1234-4abc-8abc-1234567890ab";

    @Bean OpenAPI schedulerOpenApi(){
        return new OpenAPI()
            .info(new Info().title("Kalachakra Dispatch API").version("0.23.0")
                .description("UNIX cron scheduling, business calendars, forecasting and tenant execution callbacks. Management routes require deployment-level access control. Executor callbacks require a tenant bearer secret."))
            .components(new Components().addSecuritySchemes(SECURITY,new SecurityScheme()
                .type(SecurityScheme.Type.HTTP).scheme("bearer")
                .description("Tenant executor secret configured on the server; not the execution claim token."))
                .addSecuritySchemes(EVENT_SECURITY,new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer")
                    .description("Tenant event producer secret (kalachakra.event-tokens); separate from executor credentials.")));
    }

    @Bean OpenApiCustomizer schedulerApiExamples(ObjectMapper mapper)throws IOException{
        JsonNode catalog;
        try(var in=Objects.requireNonNull(getClass().getResourceAsStream("/api-catalog.json"))){
            catalog=mapper.readTree(in);
        }
        return api->{
            for(JsonNode entry:catalog){
                var path=api.getPaths().get(entry.path("path").asText());
                if(path==null)throw new IllegalStateException("Documented path not registered: "+entry.path("path"));
                var operation=path.readOperationsMap().get(PathItem.HttpMethod.valueOf(entry.path("method").asText()));
                if(operation==null)throw new IllegalStateException("Documented operation not registered: "+entry);
                operation.setSummary(entry.path("summary").asText());
                operation.setDescription(entry.path("description").asText());
                operation.setTags(List.of(entry.path("tag").asText()));
                if(entry.path("security").asBoolean()||entry.path("eventSecurity").asBoolean()){
                    operation.setSecurity(List.of(new SecurityRequirement().addList(entry.path("eventSecurity").asBoolean()?EVENT_SECURITY:SECURITY)));
                    if(operation.getParameters()!=null)
                        operation.getParameters().removeIf(p->"Authorization".equalsIgnoreCase(p.getName()));
                }
                if(operation.getParameters()!=null)for(Parameter p:operation.getParameters()){
                    if(entry.path("parameters").has(p.getName()))p.setExample(mapper.convertValue(entry.path("parameters").get(p.getName()),Object.class));
                    else if("path".equals(p.getIn()))p.setExample(switch(p.getName()){
                        case "tenant"->"finance";case "job"->"report";case "calendar"->"india-v1";
                        case "id","execution"->UUID_EXAMPLE;case "eventId"->"FILE-001";default->"example";
                    });
                }
                if(entry.has("body")&&operation.getRequestBody()!=null){
                    var content=operation.getRequestBody().getContent();
                    if(content!=null){
                        var media=content.get("application/json");
                        if(media==null&&!content.isEmpty())media=content.values().iterator().next();
                        if(media!=null)media.setExample(mapper.convertValue(entry.get("body"),Object.class));
                    }
                }
                if(entry.has("multipart")){
                    var parts=entry.get("multipart");
                    var schema=new ObjectSchema();
                    schema.addProperty("file",new StringSchema().format("binary").description("Calendar file; maximum 2 MiB"));
                    schema.addRequiredItem("file");
                    var media=new MediaType();
                    if(parts.has("definition")){
                        var def=new ObjectSchema();
                        def.set$ref("#/components/schemas/CalendarInput");
                        // OpenAPI 3.1 allows sibling example data; also put the example on the media type.
                        def.setExample(mapper.convertValue(parts.get("definition"),Object.class));
                        schema.addProperty("definition",def);
                        schema.addRequiredItem("definition");
                        media.addEncoding("definition",new Encoding().contentType("application/json"));
                    }
                    media.setSchema(schema);
                    operation.setRequestBody(new RequestBody().required(true).content(new Content().addMediaType("multipart/form-data",media)));
                }
                String success=entry.path("status").asText();
                var responses=operation.getResponses();
                ApiResponse good=responses.get(success);
                if(good==null){good=responses.remove("200");if(good==null)good=new ApiResponse();responses.addApiResponse(success,good);}
                if(!"200".equals(success))responses.remove("200");
                good.setDescription(switch(success){case "201"->"Created";case "202"->"Accepted";case "204"->"No content";default->"Success";});
                if("204".equals(success))good.setContent(null);
                if(entry.has("download"))good.setContent(new Content().addMediaType(entry.path("download").path("type").asText(),
                    new MediaType().schema(new StringSchema().format("binary"))));
                for(JsonNode error:entry.path("errors")){
                    String code=error.asText();
                    responses.addApiResponse(code,new ApiResponse().description(switch(code){
                        case "400"->"Invalid request";
                        case "401"->"Missing or incorrect tenant bearer token";
                        case "404"->"Resource not found or outside tenant";
                        case "409"->entry.path("eventSecurity").asBoolean()?"Event ID conflict or schedule version changed":entry.path("security").asBoolean()?"Stale claim or conflicting outcome":"Duplicate, invalid reference or concurrent change";
                        case "503"->"Database error";
                        default->"Request failed";
                    }));
                }
            }
        };
    }
}
