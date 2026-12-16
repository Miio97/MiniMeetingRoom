FROM golang:1.25 AS build
WORKDIR /src
COPY media/video/go.* ./
RUN go mod download
COPY media/video/*.go ./
RUN CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o /sfu .
FROM scratch
COPY --from=build /sfu /sfu
USER 10001:10001
ENTRYPOINT ["/sfu"]
