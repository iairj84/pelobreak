# PeloBreak Ride 0.8.39

The bike app only. The phone app stays at 0.8.38.

## YouTube class timing

The ride clock now waits for the YouTube video to start playing before it
starts. Before, the clock started at once and ran ahead by the video load time,
so the class targets and countdowns did not line up with the video.

- The top bar says **Starting video…** while the ride waits.
- If the video fails to load, or has not started after 12 seconds, the ride
  clock starts anyway.
