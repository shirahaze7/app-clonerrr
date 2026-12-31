#!/bin/sh
# 仮想化エンジン（Blacks-BlackBox、Apache-2.0）をコミット固定で取得する。
# エンジン本体はこのリポジトリに含めず、ビルド時に engine/ へ展開する。
set -eu
ENGINE_REPO="https://github.com/Black00Z/Blacks-BlackBox.git"
ENGINE_COMMIT="ef0b30d8d7291b152ac35b1c46915927ead294c8"
cd "$(dirname "$0")/.."
if [ -d engine/.git ]; then
    git -C engine fetch --depth 1 origin "$ENGINE_COMMIT"
    git -C engine checkout -q "$ENGINE_COMMIT"
else
    rm -rf engine
    git init -q engine
    git -C engine remote add origin "$ENGINE_REPO"
    git -C engine fetch --depth 1 origin "$ENGINE_COMMIT"
    git -C engine checkout -q FETCH_HEAD
fi
echo "engine: $(git -C engine rev-parse HEAD)"
