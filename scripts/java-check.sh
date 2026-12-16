set -euo pipefail
cd "$(dirname "$0")/.."
out=$(cd "$1" && pwd)
shift
. scripts/host-env.sh "${out}"
cache=${FLOW_CACHE:-${out}/archives}
version=$(python3 -B -Werror scripts/quality.py "${out}" java)
javac -J--add-exports=jdk.compiler/com.sun.tools.javac.{api,code,file,main,model,parser,processing,tree,util}=ALL-UNNAMED \
    -J--add-opens=jdk.compiler/com.sun.tools.javac.comp=ALL-UNNAMED \
    -processorpath "${cache}/checker-${version}.jar" \
    -processor org.checkerframework.checker.nullness.NullnessChecker \
    -Astubs=scripts/android.astub -Alint=all -Xlint:all -Werror --release 17 \
    -classpath "${ANDROID_JAR}:${cache}/checker-qual-android-${version}.jar" "$@"
