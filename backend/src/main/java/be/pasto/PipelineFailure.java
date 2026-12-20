package be.pasto;

final class PipelineFailure extends RuntimeException {
    enum Reason { TIMEOUT, UNREACHABLE, REJECTED, INVALID_RESPONSE, NOT_CONFIGURED, CANCELLED }

    private final Reason reason;
    private final Integer httpStatus;

    PipelineFailure(Reason reason) {
        this(reason, null);
    }

    PipelineFailure(Reason reason, Integer httpStatus) {
        super(reason.name());
        this.reason = reason;
        this.httpStatus = httpStatus;
    }

    Reason reason() { return reason; }
    Integer httpStatus() { return httpStatus; }
}
