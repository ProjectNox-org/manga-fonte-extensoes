# Suwayomi loads extensions on the JVM via dex2jar, which rejects the bytecode R8
# produces when KeiSource's client builder is fully inlined into one method.
-dontoptimize
