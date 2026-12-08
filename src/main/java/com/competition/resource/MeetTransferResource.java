package com.competition.resource;

import com.competition.i18n.Messages;
import com.competition.service.MeetTransferService;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.util.concurrent.Callable;

/**
 * Moving one meet to another PC as a single file (mlaic-meet). Request bodies
 * are the file itself, whatever content type the browser gives it.
 * A ConflictException (discipline conflict, other app version, a meet that
 * would be replaced) is mapped to 409 by ConflictExceptionMapper.
 */
@Path("/meet-transfer")
public class MeetTransferResource {
    private static final Logger logger = LoggerFactory.getLogger(MeetTransferResource.class);

    @Inject
    private MeetTransferService meetTransferService;

    public MeetTransferResource() {
        // Default constructor for Jersey
    }

    @GET
    @Path("/export")
    @Produces(MediaType.APPLICATION_JSON)
    public Response export() {
        try {
            MeetTransferService.Export export = meetTransferService.export();
            return Response.ok(export.content(), MediaType.APPLICATION_JSON)
                .header("Content-Disposition", "attachment; filename=\"" + export.fileName() + "\"")
                .header("Cache-Control", "no-store")
                .build();
        } catch (Exception e) {
            logger.error("Failed to export the meet", e);
            return failed("export meet");
        }
    }

    @POST
    @Path("/preview")
    @Consumes(MediaType.WILDCARD)
    @Produces(MediaType.APPLICATION_JSON)
    public Response preview(InputStream file) {
        return handle("preview meet file", () -> meetTransferService.preview(file));
    }

    @POST
    @Path("/import")
    @Consumes(MediaType.WILDCARD)
    @Produces(MediaType.APPLICATION_JSON)
    public Response importMeet(@QueryParam("replace_existing") @DefaultValue("false") boolean replaceExisting,
                               InputStream file) {
        return handle("import meet", () -> meetTransferService.importPackage(file, replaceExisting));
    }

    private Response handle(String action, Callable<Object> call) {
        try {
            return Response.ok(call.call()).build();
        } catch (IllegalArgumentException e) {
            logger.warn("Invalid meet file: {}", e.getMessage());
            return Response.status(Response.Status.BAD_REQUEST)
                .type(MediaType.APPLICATION_JSON)
                .entity(ErrorBody.of(e.getMessage()))
                .build();
        } catch (RuntimeException e) {
            throw e; // ConflictException -> 409
        } catch (Exception e) {
            logger.error("Failed to {}", action, e);
            return failed(action);
        }
    }

    private static Response failed(String action) {
        return Response.serverError()
            .type(MediaType.APPLICATION_JSON)
            .entity(ErrorBody.of(Messages.get("error.failed", action)))
            .build();
    }
}
