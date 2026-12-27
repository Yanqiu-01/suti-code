#!/bin/bash
# Optional toolchain; never installed by the minimal Shell/Python bootstrap.
set -eu
export DEBIAN_FRONTEND=noninteractive
APT='apt-get -o APT::Sandbox::User=root -o Dpkg::Use-Pty=0 -o Acquire::Retries=2'
$APT update
$APT -y --no-install-recommends install golang-go
$APT clean
mkdir -p /tmp/andcode-go-check
printf 'package main\nfunc main() { println("ANDCODE_GO_READY") }\n' >/tmp/andcode-go-check/main.go
go version
GOTOOLCHAIN=local CGO_ENABLED=0 go run /tmp/andcode-go-check/main.go
rm -rf /tmp/andcode-go-check
