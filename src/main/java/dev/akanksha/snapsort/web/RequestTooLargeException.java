package dev.akanksha.snapsort.web;

import java.io.IOException;

/** Thrown while reading a request body that grew past the cap (e.g. chunked, no Content-Length). */
class RequestTooLargeException extends IOException {

    RequestTooLargeException() {
        super("Request too large");
    }
}
