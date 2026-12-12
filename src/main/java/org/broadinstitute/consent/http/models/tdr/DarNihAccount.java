package org.broadinstitute.consent.http.models.tdr;

/**
 * The NIH account that a DAR holds for one person: the submitter's linked account saved at
 * submission, or the eRA Commons ID the submitter typed for a collaborator.
 */
public record DarNihAccount(String darCode, String nihUsername) {}
