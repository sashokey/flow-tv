package local.flowtv.player;

final class Buffering {
    enum State { STARTING, PAUSED, READY, STALLED }

    private State previous = State.READY;

    boolean update(State state) {
        boolean sustained = state == State.STALLED && previous == State.STALLED;
        previous = state;
        return state == State.STARTING || sustained;
    }
}
