package com.competition.resource;

import com.competition.config.BuildInfo;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.util.HashMap;
import java.util.Map;

@Path("/build-info")
@Produces(MediaType.APPLICATION_JSON)
public class BuildInfoResource {

    public BuildInfoResource() {
        // Default constructor for Jersey
    }

    @GET
    public Response getBuildInfo() {
        Map<String, Object> info = new HashMap<>();
        info.put("buildTime", BuildInfo.timestamp());
        return Response.ok(info).build();
    }
}
