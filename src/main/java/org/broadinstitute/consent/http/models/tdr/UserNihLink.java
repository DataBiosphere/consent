package org.broadinstitute.consent.http.models.tdr;

/**
 * The NIH account linked to a DUOS user and the expiration of that link, read together in one query
 * so that the expiration always belongs to the account.
 *
 * @param linkExpiration The saved expiration, in epoch milliseconds. Null if there is none
 */
public record UserNihLink(
    Integer userId, String email, String nihUsername, String linkExpiration) {}
