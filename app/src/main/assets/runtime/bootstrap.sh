#!/bin/bash
set -eu
export DEBIAN_FRONTEND=noninteractive
# All repository signatures remain enforced. Initial image does not yet contain CA certificates.
APT='apt-get -o APT::Sandbox::User=root -o Dpkg::Use-Pty=0 -o Acquire::Retries=2 -o Acquire::http::Timeout=40 -o Acquire::https::Timeout=40'
printf '#!/bin/sh\nexit 101\n' > /usr/sbin/policy-rc.d
chmod 755 /usr/sbin/policy-rc.d
$APT update
$APT -y --no-install-recommends install ca-certificates curl git python3 python3-venv python3-pip unzip zip
sed -i 's|http://ports.ubuntu.com|https://ports.ubuntu.com|g' /etc/apt/sources.list.d/ubuntu.sources
mkdir -p /opt/andcode/bin /andcode/gradle /andcode/selftest
$APT clean
printf '\n=== Checking installed tools ===\n'
python3 -c 'import subprocess,ssl,sqlite3; assert subprocess.check_output(["/bin/sh","-c","printf local-ok"]).decode()=="local-ok"; print("Python subprocess / SSL / SQLite: OK")'
git --version
printf 'ANDCODE_BASE_READY\n'
