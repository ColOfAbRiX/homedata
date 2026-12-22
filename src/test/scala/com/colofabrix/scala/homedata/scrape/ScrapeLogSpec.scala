package com.colofabrix.scala.homedata.scrape

import cats.effect.IO
import com.colofabrix.scala.homedata.tado.IOValues
import java.nio.file.Files
import java.time.OffsetDateTime
import org.scalatest.freespec.AnyFreeSpecLike
import org.scalatest.matchers.should.Matchers

final class ScrapeLogSpec extends AnyFreeSpecLike with Matchers with IOValues {

  "ScrapeLog" - {

    "ignore duplicate entries" in {
      val path      = Files.createTempFile("homedata-scrape-log-", ".log")
      val timestamp = OffsetDateTime.parse("2026-12-21T09:00:00Z")

      val size =
        ScrapeLog.make[IO](path)
          .use { log =>
            for
              _ <- log.logEntry(ScrapeService.Tado, timestamp, "Living Room")
              _ <- log.logEntry(ScrapeService.Tado, timestamp, "Living Room")
              _ <- log.logEntry(ScrapeService.Tado, timestamp, "Office")
            yield log.size
          }
          .result()

      size shouldBe 2
      Files.deleteIfExists(path)
    }

  }

}
