package moe.shizuku.manager.home

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import moe.shizuku.manager.R
import moe.shizuku.manager.databinding.HomeItemContainerBinding
import moe.shizuku.manager.databinding.HomeUpdateBinding
import moe.shizuku.manager.utils.CustomTabsHelper
import moe.shizuku.manager.utils.UpdateChecker
import rikka.recyclerview.BaseViewHolder
import rikka.recyclerview.BaseViewHolder.Creator

/** A newer release of this fork is out: tapped, its page opens, to download it from. */
class UpdateViewHolder(private val binding: HomeUpdateBinding, root: View) :
    BaseViewHolder<UpdateChecker.Release>(root) {

    companion object {
        val CREATOR = Creator<UpdateChecker.Release> { inflater: LayoutInflater, parent: ViewGroup? ->
            val outer = HomeItemContainerBinding.inflate(inflater, parent, false)
            val inner = HomeUpdateBinding.inflate(inflater, outer.root, true)
            UpdateViewHolder(inner, outer.root)
        }
    }

    init {
        root.setOnClickListener { v: View -> CustomTabsHelper.launchUrlOrCopy(v.context, data.url, false) }
    }

    override fun onBind() {
        binding.root.findViewById<android.widget.TextView>(android.R.id.text2).text =
            context.getString(R.string.home_update_summary, data.version)
    }
}
