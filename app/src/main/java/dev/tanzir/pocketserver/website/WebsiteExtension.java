package dev.tanzir.pocketserver.website;

import dev.tanzir.pocketserver.functions.FunctionExecutor;
import dev.tanzir.pocketserver.functions.FunctionHostBridge;
import dev.tanzir.pocketserver.functions.FunctionRouter;
import dev.tanzir.pocketserver.http.AuthGate;
import dev.tanzir.pocketserver.http.Pages;
import dev.tanzir.pocketserver.http.Request;
import dev.tanzir.pocketserver.http.Response;
import dev.tanzir.pocketserver.http.Router;
import dev.tanzir.pocketserver.http.ShareDescriptor;
import dev.tanzir.pocketserver.http.ShareStorage;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.function.Supplier;

/**
 * Combines WebsiteHandler, FormHandler, DeployController, and optional M8 Functions
 * into a Router.ExtensionHandler for WEBSITE shares.
 */
public final class WebsiteExtension implements Router.ExtensionHandler {
    private final WebsiteHandler websiteHandler;
    private final FormHandler formHandler;
    private final DeployController deployController;
    private volatile ReleaseManager releaseManager;
    private volatile FunctionExecutor functionExecutor;
    private volatile Supplier<FunctionHostBridge> hostBridgeFactory;

    public WebsiteExtension(WebsiteHandler websiteHandler, FormHandler formHandler, DeployController deployController) {
        this.websiteHandler = websiteHandler;
        this.formHandler = formHandler;
        this.deployController = deployController;
    }

    public void enableFunctions(ReleaseManager releaseManager, FunctionExecutor executor,
                                Supplier<FunctionHostBridge> hostBridgeFactory) {
        this.releaseManager = releaseManager;
        this.functionExecutor = executor;
        this.hostBridgeFactory = hostBridgeFactory;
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

        // Normal website serving (invoked after AuthGate if share has a password)
        if (session != null) {
            // Check M8 functions/<route>.js in live release before falling through to static files
            FunctionExecutor exec = this.functionExecutor;
            ReleaseManager rm = this.releaseManager;
            Supplier<FunctionHostBridge> bridgeFactory = this.hostBridgeFactory;
            if (exec != null && rm != null && bridgeFactory != null && !normalizedPath.startsWith("/_ps/")) {
                int live = rm.loadManifest().live();
                if (live > 0) {
                    File releaseRoot = rm.releaseDir(live);
                    FunctionRouter.RouteMatch match = FunctionRouter.resolve(releaseRoot, normalizedPath);
                    if (match != null) {
                        return exec.invoke(match.scriptFile(), match.params(), request, share,
                                bridgeFactory.get(), pages);
                    }
                }
            }
            return websiteHandler.handleLive(request, share, storage, pages);
        }
        return null;
    }
}
