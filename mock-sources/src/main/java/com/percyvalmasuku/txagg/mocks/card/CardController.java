package com.percyvalmasuku.txagg.mocks.card;

import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /card/transactions}, as fixed by {@code sources/card.openapi.yaml}: page-number
 * pagination over a customer's records in arrival order. Parameters are read as text and checked
 * here, so every refusal has the description's error body and never repeats the value sent.
 */
@RestController
public class CardController {

    static final int DEFAULT_SIZE = 50;
    static final int MAX_SIZE = 200;

    private static final Pattern UUID_FORM = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Pattern DIGITS = Pattern.compile("^[0-9]{1,10}$");

    private final CardMock card;

    public CardController(CardMock card) {
        this.card = card;
    }

    /** The {@code CardTransactionPage} body. */
    public record CardTransactionPage(
            List<CardTransaction> content, int page, int size, long totalElements, int totalPages) {}

    /** The {@code CardError} body. */
    public record CardError(String code, String message) {

        static ResponseEntity<CardError> invalid(String message) {
            return ResponseEntity.badRequest().body(new CardError("INVALID_PARAMETER", message));
        }
    }

    @GetMapping(path = "/card/transactions", produces = "application/json")
    public ResponseEntity<?> list(
            @RequestParam(required = false) String customerId,
            @RequestParam(required = false) String page,
            @RequestParam(required = false) String size) {
        if (customerId == null || !UUID_FORM.matcher(customerId).matches()) {
            return CardError.invalid("customerId is required and must be a UUID");
        }
        int pageNumber = page == null ? 0 : nonNegativeInt(page);
        if (pageNumber < 0) {
            return CardError.invalid("page must be an integer of 0 or more");
        }
        int pageSize = size == null ? DEFAULT_SIZE : nonNegativeInt(size);
        if (pageSize < 1 || pageSize > MAX_SIZE) {
            return CardError.invalid("size must be an integer from 1 to " + MAX_SIZE);
        }

        CardTransactionStore.Slice slice = card.page(UUID.fromString(customerId), pageNumber, pageSize);
        int totalPages = (int) ((slice.totalElements() + pageSize - 1) / pageSize);
        return ResponseEntity.ok(new CardTransactionPage(
                slice.content(), pageNumber, pageSize, slice.totalElements(), totalPages));
    }

    /** The value as a 32-bit integer of 0 or more, or -1 when it is not one. */
    private static int nonNegativeInt(String value) {
        if (!DIGITS.matcher(value).matches()) {
            return -1;
        }
        long parsed = Long.parseLong(value);
        return parsed > Integer.MAX_VALUE ? -1 : (int) parsed;
    }
}
