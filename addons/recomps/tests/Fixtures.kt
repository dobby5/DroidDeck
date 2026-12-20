// The catalogs' formats in miniature, read through the add-on's shapes as the host reads the real feeds.
import com.droiddeck.addon.testing
import kotlin.js.JSON

private const val RECOMPA = """
{
  "schema_version": 1,
  "ports": [
    {
      "id": "sonic-cd",
      "name": "Sonic CD RSDKv3",
      "game": "Sonic CD",
      "original_platform": "pc",
      "type": "decomp",
      "forks": [
        {
          "repo": "Rubberduckycooly/Sonic-CD-11-Decompilation",
          "asset_pattern": "(?i)\\.apk$",
          "downloads": 900,
          "release": {
            "tag": "1.3.3",
            "published_at": "2026-10-01T00:00:00Z",
            "prerelease": false,
            "asset": {
              "name": "SonicCD.apk",
              "url": "https://example.invalid/SonicCD.apk",
              "size": 10,
              "sha256": "AB"
            }
          },
          "package": "org.rems.soniccd",
          "signer_sha256": "CC",
          "signers": [
            {
              "sha256": "DD",
              "decision": "accept"
            },
            {
              "sha256": "EE",
              "decision": "reject"
            }
          ]
        }
      ],
      "requirements": {
        "abi": [
          "arm64-v8a"
        ],
        "min_sdk": 24
      },
      "assets": [
        {
          "id": "data",
          "label": "Sonic CD Data.rsdk",
          "accepted": [],
          "manual": true,
          "delivery": {
            "mode": "shared_folder",
            "path": "RSDK/v3/",
            "filename": "Data.rsdk"
          },
          "instructions_md": "Put `Data.rsdk` from **Steam** (store.steampowered.com/app/200940) in RSDK/v3."
        }
      ],
      "art": {
        "cover": "https://example.invalid/c.png",
        "screenshots": [
          "https://example.invalid/s.jpg"
        ]
      },
      "description": "Decomp.",
      "downloads": 900,
      "added_at": "2026-01-01T00:00:00Z"
    },
    {
      "id": "balatro",
      "name": "Balatro Dual Screen",
      "game": "Balatro",
      "original_platform": "pc",
      "type": "recomp",
      "forks": [
        {
          "repo": "a/balatro",
          "asset_pattern": "(?i)\\.apk$",
          "downloads": 5,
          "release": {
            "tag": "v1",
            "published_at": "2026-11-01T00:00:00Z",
            "asset": {
              "name": "b.zip",
              "url": "https://example.invalid/b.zip",
              "size": 1,
              "sha256": "aa"
            }
          },
          "package": "a.balatro",
          "signer_sha256": "ff",
          "zip_entry": "balatro.*\\.apk"
        },
        {
          "repo": "b/unreleased",
          "asset_pattern": "x",
          "downloads": 0,
          "release": null
        }
      ],
      "requirements": {
        "abi": [
          "arm64-v8a"
        ],
        "min_sdk": 29,
        "vulkan": true
      },
      "assets": [
        {
          "id": "exe",
          "label": "Balatro.exe",
          "accepted": [],
          "zip_ok": true,
          "delivery": {
            "mode": "in_app_picker"
          },
          "instructions_md": ""
        }
      ],
      "description": "",
      "downloads": 5,
      "added_at": ""
    },
    {
      "id": "zelda",
      "name": "Zelda64",
      "game": "Majora",
      "original_platform": "n64",
      "type": "recomp",
      "forks": [],
      "requirements": {},
      "description": "",
      "added_at": ""
    }
  ]
}
"""

private const val BUDDY_CATALOG = """
{
  "games": [
    {
      "id": "github:x/devilutionx",
      "slug": "devx",
      "title": "Diablo (DevilutionX)",
      "console": "PC (Windows)",
      "repo": "x/devilutionX",
      "repoUrl": "https://github.com/x/devilutionX",
      "boxartUrl": "https://example.invalid/d.png",
      "downloads": 50,
      "listedAt": "2026-02-02",
      "latestVersion": "1.5",
      "aka": null
    },
    {
      "id": "github:rubberduckycooly/sonic-cd-11-decompilation",
      "slug": "scd",
      "title": "Sonic CD",
      "console": "PC (Windows)",
      "repo": "Rubberduckycooly/Sonic-CD-11-Decompilation",
      "downloads": 2000
    },
    {
      "id": "github:y/n64",
      "slug": "n64",
      "title": "N64 thing",
      "console": "Nintendo 64",
      "repo": "y/n64"
    }
  ]
}
"""

private const val BUDDY_PLANS = """
{
  "plans": {
    "github:x/devilutionx": {
      "tag": "1.5",
      "targets": {
        "linux": {
          "games": [
            {
              "game_title": "Diablo",
              "build": {
                "method": "release",
                "release_asset": "devx.tar.gz"
              },
              "game_files": []
            }
          ]
        },
        "android": {
          "games": [
            {
              "game_title": "Diablo",
              "build": {
                "method": "release",
                "release_asset": "devilutionx.apk",
                "release_tag": "1.5.0",
                "package_id": "org.diasurgical.devilutionx",
                "scanned": {
                  "sha256": "BEEF"
                }
              },
              "game_files": [
                {
                  "label": "DIABDAT.MPQ",
                  "description": "From GOG.",
                  "expected_filename": "DIABDAT.MPQ",
                  "how_provided": "folder",
                  "push_to": "Android/data/org.diasurgical.devilutionx/files",
                  "expected_hashes": [
                    {
                      "algo": "md5",
                      "value": "x"
                    }
                  ]
                }
              ]
            }
          ]
        }
      }
    },
    "github:rubberduckycooly/sonic-cd-11-decompilation": {
      "targets": {
        "android": {
          "games": [
            {
              "build": {
                "method": "release",
                "release_asset": "s.apk"
              },
              "game_files": []
            }
          ]
        }
      }
    },
    "github:z/source": {
      "targets": {
        "android": {
          "games": [
            {
              "build": {
                "method": "source",
                "release_asset": null
              },
              "game_files": []
            }
          ]
        }
      }
    }
  },
  "updatedAt": "x"
}
"""

private const val UPDATES = """
{
  "ports": [
    {
      "id": "ac2",
      "name": "AC2",
      "game": "Assassin's Creed II",
      "original_platform": "pc",
      "type": "recomp",
      "forks": [
        {
          "repo": "z/ac2",
          "package": "ch.plum.ac2",
          "signer_sha256": "NEW",
          "release": {
            "tag": "v0.7.0",
            "published_at": "x",
            "asset": {
              "name": "ac2-x86_64.apk",
              "url": "https://e.invalid/x86.apk",
              "sha256": "x86sha",
              "abis": [
                "x86_64"
              ]
            },
            "variants": [
              {
                "name": "ac2-arm64.apk",
                "url": "https://e.invalid/arm.apk",
                "sha256": "ARMSHA",
                "abis": [
                  "arm64-v8a"
                ]
              }
            ]
          },
          "history": [
            {
              "tag": "v0.6.0",
              "asset": {
                "name": "old.apk",
                "url": "u",
                "sha256": "OLDSHA"
              }
            }
          ],
          "former_lines": [
            {
              "signer_sha256": "OLDKEY",
              "package": "ch.plum.ac2",
              "release": {
                "tag": "v0.1.8",
                "asset": {
                  "name": "a",
                  "url": "u",
                  "sha256": "FORMERSHA"
                }
              }
            }
          ]
        },
        {
          "repo": "j/zipped",
          "package": "j.z",
          "signer_sha256": "aa",
          "release": {
            "tag": "3.9",
            "asset": {
              "name": "j.zip",
              "url": "https://e.invalid/j.zip",
              "sha256": "zipsha",
              "entry": {
                "path": "inner/j.apk",
                "sha256": "ENTRYSHA"
              }
            }
          }
        }
      ],
      "assets": [
        {
          "id": "a",
          "label": "Game folder",
          "delivery": {
            "mode": "in_app_picker"
          },
          "instructions_md": "Copy `main.pak` and the `properties` folder to `Android/data/io.x.pvz/files/`. Never `../bad`."
        },
        {
          "id": "b",
          "label": "ZIP of REPO_Data",
          "zip_ok": true,
          "delivery": {
            "mode": "in_app_picker"
          },
          "instructions_md": "Compress it into a `.zip` and pick it."
        }
      ],
      "requirements": {
        "abi": [
          "arm64-v8a"
        ],
        "min_sdk": 29
      },
      "description": "",
      "added_at": ""
    }
  ]
}
"""

object Fixtures {
    val recompa: dynamic get() = JSON.parse(RECOMPA)
    val buddyCatalog: dynamic get() = JSON.parse(BUDDY_CATALOG)
    val buddyPlans: dynamic get() = JSON.parse(BUDDY_PLANS)
    val updates: dynamic get() = JSON.parse(UPDATES)

    fun shapedRecompa(): dynamic = testing.shape(recompa, Catalog.RECOMPA_SHAPE)
    fun shapedUpdates(): dynamic = testing.shape(updates, Catalog.RECOMPA_SHAPE)
    fun shapedBuddy(): dynamic = testing.shape(buddyCatalog, Catalog.DECOMP_BUDDY_SHAPE)
    fun shapedPlans(): dynamic = testing.shape(buddyPlans, Catalog.PLANS_SHAPE)

    fun ports(): List<Port> {
        val plans = Catalog.androidPlans(shapedPlans())
        return Catalog.merge(Catalog.fromRecompa(shapedRecompa(), listOf("arm64-v8a")), Catalog.fromDecompBuddy(shapedBuddy(), plans))
    }

    fun need(text: String): DataNeed = DataNeed(
        id = "d", label = "Game files", instructions = text, delivery = Delivery.SHARED_FOLDER, path = null, fileName = null, zipOk = true,
        pathSource = PathSource.CATALOG, wantsZip = false, names = emptyList(), os = null, hint = "",
    )
}
