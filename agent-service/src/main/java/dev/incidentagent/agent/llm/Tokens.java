package dev.incidentagent.agent.llm;

/**
 * Tokens of one or more model calls.
 *
 * @param input      everything sent, including the two cached parts below
 * @param cacheRead  the part of the input that the provider still had, at a lower price
 * @param cacheWrite the part of the input that the provider stored for the next call, at a higher price on some models
 * @param output     everything the model wrote, including hidden reasoning
 */
public record Tokens(int input, int cacheRead, int cacheWrite, int output) {

    public static final Tokens NONE = new Tokens(0, 0, 0, 0);

    public Tokens plus(Tokens other) {
        return new Tokens(input + other.input, cacheRead + other.cacheRead, cacheWrite + other.cacheWrite,
                output + other.output);
    }

    public int total() {
        return input + output;
    }
}
