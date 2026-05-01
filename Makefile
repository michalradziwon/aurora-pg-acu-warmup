IMAGE_NAME ?= aurora-pg-warmup
IMAGE_TAG  ?= $(shell git rev-parse --short HEAD 2>/dev/null || echo dev)
ECR        ?=

.PHONY: build push clean help

help:
	@echo "Targets: build, push (ECR=...), clean"

build:
	docker build -t $(IMAGE_NAME):$(IMAGE_TAG) -t $(IMAGE_NAME):latest .

push:
	@test -n "$(ECR)" || (echo "ECR=<account>.dkr.ecr.<region>.amazonaws.com required" && exit 1)
	docker tag $(IMAGE_NAME):$(IMAGE_TAG) $(ECR)/$(IMAGE_NAME):$(IMAGE_TAG)
	docker tag $(IMAGE_NAME):latest $(ECR)/$(IMAGE_NAME):latest
	docker push $(ECR)/$(IMAGE_NAME):$(IMAGE_TAG)
	docker push $(ECR)/$(IMAGE_NAME):latest

clean:
	mvn -q -B clean || true
	-docker rmi $(IMAGE_NAME):$(IMAGE_TAG) $(IMAGE_NAME):latest 2>/dev/null
