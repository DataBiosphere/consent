package org.broadinstitute.consent.http.filters;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.broadinstitute.consent.http.exceptions.RequestTooLargeException;

/**
 * Bounds the parts of a multipart body as it is read, following mimepull's framing so a body can't
 * frame its parts one way for this stream and another for the parser. Where the two could still
 * differ it errs toward refusing: every occurrence of the boundary counts as a part, and one that
 * opens a line may start a part. Past a limit, a read throws {@link RequestTooLargeException}.
 */
final class MultipartLimitStream extends FilterInputStream {

  private enum State {
    PREAMBLE,
    BOUNDARY_LINE,
    HEADERS,
    BODY,
    EPILOGUE
  }

  private static final int MAX_BOUNDARY_PADDING = 1000;

  private final MultipartLimits limits;
  private final byte[] delimiter;
  private final int[] fallback;

  private State state = State.PREAMBLE;
  private int matched;
  private long sinceLineBreak;
  private int delimiters;
  private int headerLength;
  private int totalHeaderBytes;
  private int lineLength;
  private State resumeState;
  private int leadingDashes;
  private int padding;
  private boolean blankLine;
  private boolean afterCarriageReturn;

  MultipartLimitStream(InputStream in, MultipartLimits limits, String boundary) {
    super(in);
    this.limits = limits;
    this.delimiter = ("--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
    this.fallback = fallback(delimiter);
  }

  /** Bytes read again after a reset would be scanned twice, so marks are refused. */
  @Override
  public boolean markSupported() {
    return false;
  }

  /** Does nothing: the wrapped stream must not keep a mark this stream can't follow. */
  @Override
  public void mark(int readLimit) {
    // Marks are not supported.
  }

  @Override
  public void reset() throws IOException {
    throw new IOException("mark/reset not supported");
  }

  @Override
  public int read() throws IOException {
    int value = super.read();
    if (value == -1) {
      end();
    } else {
      scan((byte) value);
    }
    return value;
  }

  @Override
  public int read(byte[] buffer, int offset, int length) throws IOException {
    int count = super.read(buffer, offset, length);
    if (count == -1) {
      end();
    }
    for (int i = offset; i < offset + count; i++) {
      scan(buffer[i]);
    }
    return count;
  }

  /**
   * A body the parser accepts ends with its closing boundary. One that ends sooner is refused: the
   * parser reads headers cut off by the end again as the part's body, which the limits can't
   * follow.
   */
  private void end() throws RequestTooLargeException {
    if (state != State.EPILOGUE) {
      throw new RequestTooLargeException("Uploads must end with a closing multipart boundary");
    }
  }

  /** Skipped bytes are scanned like read ones. */
  @Override
  public long skip(long requested) throws IOException {
    return requested <= 0 ? 0 : readNBytes((int) Math.min(requested, 8192)).length;
  }

  private void scan(byte value) throws RequestTooLargeException {
    if (state == State.EPILOGUE) {
      return;
    }
    boolean atLineStart = sinceLineBreak == delimiter.length - 1;
    sinceLineBreak = value == '\r' || value == '\n' ? 0 : sinceLineBreak + 1;
    boolean matchedDelimiter = match(value);
    if (matchedDelimiter && ++delimiters > limits.maxParts() + 1) {
      throw new RequestTooLargeException(
          "Uploads must have no more than %d parts".formatted(limits.maxParts()));
    }
    boolean delimited = matchedDelimiter && (atLineStart || state == State.PREAMBLE);
    switch (state) {
      case PREAMBLE -> {
        if (delimited) {
          startBoundaryLine();
        }
      }
      case BODY -> {
        if (delimited) {
          startBoundaryLine();
        }
      }
      case BOUNDARY_LINE -> {
        if (matchedDelimiter && resumeState == State.PREAMBLE) {
          state = State.PREAMBLE;
          startBoundaryLine();
        } else {
          scanBoundaryLine(value);
        }
      }
      case HEADERS -> scanHeaders(value);
    }
  }

  /**
   * Decides, as the parser does, whether the rest of a boundary's line makes it one: a closing
   * {@code --} after a part, or only spaces and tabs before the line break. The parser decides
   * within one buffer only while the spaces are few, so a longer run is refused.
   */
  private void scanBoundaryLine(byte value) throws RequestTooLargeException {
    lineLength++;
    if (value == '\n') {
      if (blankLine) {
        startHeaders();
      } else {
        rejectBoundary();
      }
      return;
    }
    if (value == '-' && leadingDashes == lineLength - 1) {
      leadingDashes++;
    }
    if (value == ' ' || value == '\t') {
      padding++;
    }
    if (afterCarriageReturn || (value != ' ' && value != '\t' && value != '\r')) {
      blankLine = false;
    }
    afterCarriageReturn = value == '\r';
    if (leadingDashes == 2 && resumeState == State.BODY) {
      state = State.EPILOGUE;
    } else if (!blankLine && leadingDashes < lineLength) {
      rejectBoundary();
    } else if (padding > MAX_BOUNDARY_PADDING) {
      throw new RequestTooLargeException(
          "Upload boundaries must be followed by no more than %d spaces or tabs"
              .formatted(MAX_BOUNDARY_PADDING));
    }
  }

  private void scanHeaders(byte value) throws RequestTooLargeException {
    countHeader();
    if (value != '\n') {
      lineLength++;
      afterCarriageReturn = value == '\r';
      return;
    }
    if (lineLength == 0 || (lineLength == 1 && afterCarriageReturn)) {
      state = State.BODY;
    }
    lineLength = 0;
    afterCarriageReturn = false;
  }

  private void startBoundaryLine() {
    resumeState = state;
    state = State.BOUNDARY_LINE;
    leadingDashes = 0;
    padding = 0;
    blankLine = true;
    afterCarriageReturn = false;
    lineLength = 0;
  }

  /** The parser did not take the boundary as one, so whatever it interrupted goes on. */
  private void rejectBoundary() {
    state = resumeState;
  }

  private void startHeaders() {
    state = State.HEADERS;
    lineLength = 0;
    afterCarriageReturn = false;
    headerLength = 0;
  }

  private void countHeader() throws RequestTooLargeException {
    if (++headerLength > limits.maxPartHeaderBytes()) {
      throw new RequestTooLargeException(
          "Upload part headers must be no larger than %d bytes"
              .formatted(limits.maxPartHeaderBytes()));
    }
    countTotalHeader();
  }

  /** Parsed headers cost far more heap than their bytes, so a request's headers are bounded too. */
  private void countTotalHeader() throws RequestTooLargeException {
    if (++totalHeaderBytes > limits.maxHeaderBytes()) {
      throw new RequestTooLargeException(
          "Upload part headers must total no more than %d bytes"
              .formatted(limits.maxHeaderBytes()));
    }
  }

  private boolean match(byte value) {
    while (matched > 0 && delimiter[matched] != value) {
      matched = fallback[matched - 1];
    }
    if (delimiter[matched] == value) {
      matched++;
    }
    if (matched == delimiter.length) {
      matched = fallback[matched - 1];
      return true;
    }
    return false;
  }

  private static int[] fallback(byte[] pattern) {
    int[] table = new int[pattern.length];
    int length = 0;
    for (int i = 1; i < pattern.length; i++) {
      while (length > 0 && pattern[i] != pattern[length]) {
        length = table[length - 1];
      }
      if (pattern[i] == pattern[length]) {
        length++;
      }
      table[i] = length;
    }
    return table;
  }
}
