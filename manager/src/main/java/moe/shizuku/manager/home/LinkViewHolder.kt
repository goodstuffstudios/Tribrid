package moe.shizuku.manager.home

import android.app.Activity
import android.content.Intent
import android.view.View
import moe.shizuku.manager.databinding.HomeItemContainerBinding
import moe.shizuku.manager.databinding.HomeManageAppsItemBinding
import rikka.recyclerview.BaseViewHolder
import rikka.recyclerview.BaseViewHolder.Creator

data class HomeLink(val title: String, val summary: String, val icon: Int, val target: Class<out Activity>? = null, val onClick: () -> Unit = {})

class LinkViewHolder(private val binding: HomeManageAppsItemBinding, root: View) : BaseViewHolder<HomeLink>(root) {

    companion object {
        val CREATOR = Creator<HomeLink> { inflater, parent ->
            val outer = HomeItemContainerBinding.inflate(inflater, parent, false)
            LinkViewHolder(HomeManageAppsItemBinding.inflate(inflater, outer.root, true), outer.root)
        }
    }

    override fun onBind() {
        binding.icon.setImageResource(data.icon)
        binding.text1.text = data.title
        binding.text2.text = data.summary
        itemView.setOnClickListener { v ->
            data.target?.let { v.context.startActivity(Intent(v.context, it)) } ?: data.onClick()
        }
    }
}
