package dev.akanksha.snapsort.web;

/** A request failed validation; the message is a short, fixed reason that never contains request data. */
class BadRequestException extends RuntimeException {

    BadRequestException(String reason) {
        super(reason);
    }
}
