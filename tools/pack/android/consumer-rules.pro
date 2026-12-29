# Native JNI symbol names must remain stable after R8.
-keep class studio.sysrv.fastwwf.pack.NativePackCompiler {
    native <methods>;
}
