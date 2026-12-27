FROM ubuntu:24.04@sha256:541f4bc68ba6724c7bbf055e3f8e9fd1be134f690a5521a22e7904249ed82f09
RUN apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
    autoconf automake build-essential ca-certificates cmake git libtool m4 ninja-build \
    patch perl pkg-config python3 unzip xz-utils && rm -rf /var/lib/apt/lists/*
USER ubuntu
ENV HOME=/home/ubuntu
WORKDIR /home/ubuntu
RUN mkdir work
WORKDIR /home/ubuntu/work
