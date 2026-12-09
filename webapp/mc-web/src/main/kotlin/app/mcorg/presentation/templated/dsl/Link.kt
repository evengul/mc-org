package app.mcorg.presentation.templated.dsl

sealed interface Link {
    val to: String

    object Home : Link {
        override val to: String = "/"
    }

    object Worlds : Link {
        override val to: String = "/worlds"

        fun world(id: Int) = World(id)

        data class World(val id: Int) : Link {
            override val to: String = "${Worlds.to}/$id"

            fun project(projectId: Int): Project {
                return Project(id, projectId)
            }

            /** Where a world opens (MCO-474), and since MCO-692 its only view of its projects. */
            fun roadmap(): Roadmap {
                return Roadmap(id)
            }

            fun settings(): Settings {
                return Settings(id)
            }

            data class Roadmap(val worldId: Int) : Link {
                override val to: String = "/worlds/$worldId/roadmap"
            }

            data class Project(val worldId: Int, val projectId: Int) : Link {
                override val to: String = "/worlds/$worldId/projects/$projectId"

                fun tasks(): Tasks {
                    return Tasks(worldId, projectId)
                }

                fun settings(): Settings {
                    return Settings(worldId, projectId)
                }

                fun checklist(): Checklist {
                    return Checklist(worldId, projectId)
                }

                /** The checklist page (MCO-740); `?edit=1` is its edit mode. */
                data class Checklist(val worldId: Int, val projectId: Int) : Link {
                    override val to: String = "/worlds/$worldId/projects/$projectId/checklist"

                    fun tick(): String = "$to/tick"
                }

                data class Settings(val worldId: Int, val projectId: Int) : Link {
                    override val to: String = "/worlds/$worldId/projects/$projectId/settings"
                }

                data class Tasks(val worldId: Int, val projectId: Int): Link {
                    override val to: String = "/worlds/$worldId/projects/$projectId/tasks"

                    fun task(taskId: Int): String {
                        return Tasks(worldId, projectId).to + "/$taskId"
                    }
                }
            }

            data class Settings(val worldId: Int) : Link {
                override val to: String = "/worlds/$worldId/settings"
            }
        }
    }

    object Ideas : Link {
        override val to: String = "/designs"

        fun single(id: Int): String {
            return "/designs/$id"
        }
    }

    object Profile : Link {
        override val to: String = "/profile"
    }

    object Privacy : Link {
        override val to: String = "/privacy"
    }

    object AdminDashboard : Link {
        override val to: String = "/admin"

        /** A world as the admin page manages it: `DELETE` removes it for a superadmin who is no member. */
        fun world(worldId: Int): String = "$to/worlds/$worldId"

        /** A reported file (MCO-780): `DELETE` removes it for good, `POST …/restore` offers it again. */
        fun file(fileId: java.util.UUID): String = "$to/files/$fileId"

        /** Whether a user reviews designs (MCO-311): `PUT` makes them a reviewer, `DELETE` stops it. */
        fun reviewer(userId: Int): String = "$to/users/$userId/reviewer"
    }
}
