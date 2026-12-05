package dev.tanzir.pocketserver.functions;

/**
 * Pluggable JS execution engine boundary: implemented by IsolatedFunctionService + QuickJsNative
 * on Android, and by a fake engine in pure JVM tests.
 */
public interface FunctionEngine {
    @FunctionalInterface
    interface HostDispatcher {
        String handleCall(String hostCallJson);
    }

    FunctionIpc.InvokeResponse evaluate(FunctionIpc.InvokeRequest request, HostDispatcher hostDispatcher);
}
