package dev.tanzir.pocketserver.functions;

/**
 * JNI wrapper for libpsquickjs.so (QuickJS-ng), intended to run strictly inside
 * IsolatedFunctionService (android:isolatedProcess="true").
 */
public final class QuickJsNative implements FunctionEngine {
    private static volatile boolean loaded;

    public interface HostCallback {
        String call(String hostCallJson);
    }

    private static final String BOOTSTRAP_JS =
            "(function(){"
            + "function hostCall(op,args){var r=JSON.parse(__ps_host_call(JSON.stringify({op:op,args:args||{}})));"
            + "if(!r.ok)throw new Error(r.error||'Host error');return r;}"
            + "var reqData=JSON.parse(__ps_request_json);"
            + "var request={method:reqData.method,path:reqData.path,query:reqData.query,headers:reqData.headers||{},"
            + "params:reqData.params||{},bodyBase64:reqData.bodyBase64||''};"
            + "var env={"
            + "DB:{prepare:function(sql){var b=[];var s={"
            + "bind:function(){for(var i=0;i<arguments.length;i++)b.push(arguments[i]);return s;},"
            + "all:function(){return hostCall('DB_QUERY',{sql:sql,bindings:b}).rows;},"
            + "first:function(){var rows=hostCall('DB_QUERY',{sql:sql,bindings:b}).rows;return rows.length?rows[0]:null;},"
            + "run:function(){return hostCall('DB_EXEC',{sql:sql,bindings:b});}"
            + "};return s;}},"
            + "KV:{get:function(k){return hostCall('KV_GET',{key:k}).value;},"
            + "put:function(k,v){return hostCall('KV_PUT',{key:k,value:String(v)});},"
            + "delete:function(k){return hostCall('KV_DELETE',{key:k});}},"
            + "FORMS:{list:function(limit){return hostCall('FORMS_LIST',{limit:limit||20}).submissions;}},"
            + "notify:function(msg){return hostCall('NOTIFY',{message:String(msg)});}"
            + "};"
            + "function Response(body,init){init=init||{};this.status=init.status||200;"
            + "this.headers=init.headers||{};this.body=body==null?'':String(body);}"
            + "Response.json=function(obj,init){init=init||{};var h=Object.assign({'Content-Type':'application/json; charset=utf-8'},init.headers||{});"
            + "return new Response(JSON.stringify(obj),{status:init.status||200,headers:h});};"
            + "globalThis.Response=Response;"
            + "var src=__ps_user_source.replace(/export\\s+default\\s+/,'var __default = ');"
            + "var fn=new Function('Response','request','env',src+'\\nreturn (typeof __default!==\"undefined\"?__default:null);');"
            + "var mod=fn(Response,request,env);"
            + "var handler=mod&&typeof mod.fetch==='function'?mod.fetch:null;"
            + "if(!handler){globalThis.__ps_result_json=JSON.stringify({error:'No default fetch(request, env) export'});return;}"
            + "Promise.resolve(handler(request,env)).then(function(res){"
            + "var out={status:(res&&res.status)||200,headers:(res&&res.headers)||{},bodyBase64:''};"
            + "var txt=res&&res.body!=null?String(res.body):'';"
            + "var bytes=[];for(var i=0;i<txt.length;i++){var c=txt.charCodeAt(i);bytes.push(c&0xFF);}"
            + "var b64='';var chars='ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';"
            + "for(var j=0;j<bytes.length;j+=3){var a=bytes[j],b=j+1<bytes.length?bytes[j+1]:0,c2=j+2<bytes.length?bytes[j+2]:0;"
            + "b64+=chars[a>>2]+chars[((a&3)<<4)|(b>>4)]+(j+1<bytes.length?chars[((b&15)<<2)|(c2>>6)]:'=')+(j+2<bytes.length?chars[c2&63]:'=');}"
            + "out.bodyBase64=b64;globalThis.__ps_result_json=JSON.stringify(out);"
            + "}).catch(function(e){globalThis.__ps_result_json=JSON.stringify({error:String(e&&e.message?e.message:e)});});"
            + "})();";

    private static synchronized void ensureLoaded() {
        if (!loaded) {
            System.loadLibrary("psquickjs");
            loaded = true;
        }
    }

    private static native String nativeEvaluate(
            String bootstrapScript,
            String userScript,
            String requestJson,
            long cpuLimitMs,
            long memoryLimitBytes,
            HostCallback hostCallback
    );

    @Override
    public FunctionIpc.InvokeResponse evaluate(FunctionIpc.InvokeRequest request, HostDispatcher hostDispatcher) {
        try {
            ensureLoaded();
            String jsonOut = nativeEvaluate(
                    BOOTSTRAP_JS,
                    request.scriptSource(),
                    request.toJson(),
                    request.cpuLimitMs(),
                    request.memoryLimitBytes(),
                    hostDispatcher::handleCall
            );
            return FunctionIpc.InvokeResponse.fromJson(jsonOut);
        } catch (Throwable t) {
            return FunctionIpc.InvokeResponse.error(500, "QuickJS engine error: " + t.getMessage());
        }
    }
}
