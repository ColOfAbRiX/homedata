package com.colofabrix.scala.homedata.octopus

import cats.effect.{ IO, Ref, Resource }
import scala.concurrent.duration.*
import java.util.concurrent.TimeUnit

private[octopus] final class PagePacer(nextRequest: Ref[IO, FiniteDuration], interval: FiniteDuration) {

  def acquire: IO[Unit] =
    IO.monotonic.flatMap { now =>
      nextRequest
        .modify { next =>
          val start = if next > now then next else now
          val wait  = start - now
          (start + interval, wait)
        }
        .flatMap(IO.sleep)
    }

}

private[octopus] object PagePacer {

  def make(requestsPerSec: Double): IO[PagePacer] =
    val safeRps  = Math.max(requestsPerSec, 0.001)
    val interval = FiniteDuration((1000000000.0 / safeRps).toLong, TimeUnit.NANOSECONDS)

    Ref.of[IO, FiniteDuration](FiniteDuration(0, TimeUnit.NANOSECONDS))
      .map(ref => new PagePacer(ref, interval))

}
