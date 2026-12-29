# usage: bash make-plugin.sh [https link of the .so]  -> dist/shader-background-phone.js (without a link, the plugin asks for one)
set -e; cd "$(dirname "$0")"; sha=$(sha256sum dist/shader-background-phone-arm64.so | cut -d' ' -f1)
sed "s|__URL__|$1|; s|__SHA256__|$sha|" shader-background-phone.template.js > dist/shader-background-phone.js; echo "$sha"
