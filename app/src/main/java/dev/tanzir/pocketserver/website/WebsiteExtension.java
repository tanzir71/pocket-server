package dev.tanzir.pocketserver.website;

import dev.tanzir.pocketserver.http.AuthGate;
import dev.tanzir.pocketserver.http.Pages;
import dev.tanzir.pocketserver.http.Request;
import dev.tanzir.pocketserver.http.Response;
import dev.tanzir.pocketserver.http.Router;
import dev.tanzir.pocketserver.http.ShareDescriptor;
import dev.tanzir.pocketserver.http.ShareStorage;

import java.io.IOException;
import java.util.List;

/**
 * Combines WebsiteHandler, FormHandler, and DeployController into a Router.ExtensionHandler
 * for WEBSITE shares.
 */
public final class WebsiteExtension implements Router.ExtensionHandler {
    private final WebsiteHandler websiteHandler;
    private final FormHandler formHandler;
    private final DeployController deployController;

    public WebsiteExtension(WebsiteHandler websiteHandler, FormHandler formHandler, DeployController deployController) {
        this.websiteHandler = websiteHandler;
        this.formHandler = formHandler;
        this.deployController = deployController;
    }

    public WebsiteHandler websiteHandler() { return websiteHandler; }
    public FormHandler formHandler() { return formHandler; }
    public DeployController deployController() { return deployController; }

    @Override
    public Response handle(Request request, AuthGate.Session session, ShareDescriptor share,
                           ShareStorage storage, Pages pages) throws IOException {
        List<String> segments = ShareStorage.parseAndValidatePath(request.rawPath);
        String normalizedPath = ShareStorage.joinPath(segments);

        // Unauthenticated extension paths (handle their own auth/protection)
        if (normalizedPath.startsWith("/_ps/forms/")) {
            return formHandler.handle(normalizedPath, request, share, pages);
        }
        if ("/_ps/deploy".equals(normalizedPath) || normalizedPath.startsWith("/_ps/deploy/")
                || normalizedPath.startsWith("/_ps/preview/")) {
            return deployController.handle(normalizedPath, request, share, storage, pages);
        }

        // Normal website page serving (invoked after AuthGate if share has a password)
        if (session != null) {
            return websiteHandler.handleLive(request, share, storage, pages);
        }
        return null;
    }
}
