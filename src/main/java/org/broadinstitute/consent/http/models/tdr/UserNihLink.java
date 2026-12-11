package org.broadinstitute.consent.http.models.tdr;

/**
 * The NIH account linked to a DUOS user and the saved expiration of the link, read together in one
 * query so that both values are from the same moment. A direct edit of the account keeps the
 * expiration of the previous account (DT-4586), so the two values can belong to different accounts.
 *
 * @param linkExpiration The saved expiration, in epoch milliseconds. Null if there is none
 */
public record UserNihLink(
    Integer userId, String email, String nihUsername, String linkExpiration) {}
